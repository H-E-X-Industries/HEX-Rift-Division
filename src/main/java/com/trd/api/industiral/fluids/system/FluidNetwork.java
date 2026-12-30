package com.trd.api.industiral.fluids.system;
import com.trd.multiblock.system.roles.IMultiblockPart;

import com.trd.block.basic.industrial.fluids.FluidPipeBlock;
import com.trd.block.entity.industrial.fluids.FluidPipeBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;

import java.util.*;

public class FluidNetwork {
    private final FluidNetworkManager manager;
    private final Set<FluidNode> nodes = new HashSet<>();
    private final UUID id = UUID.randomUUID();
    private boolean hasCheckedMeltdown = false;
    private int lastCheckedMaxTemp = Integer.MIN_VALUE;
    private int lastCheckedMaxCorr = Integer.MIN_VALUE;
    
    // Кэширование типа жидкости для оптимизации (чтобы не перебирать все ноды каждый тик)
    private Set<net.minecraft.world.level.material.Fluid> cachedFluids = null;
    private boolean isFluidCached = false;
    private int lastNodeCount = -1;

    public FluidNetwork(FluidNetworkManager manager) {
        this.manager = manager;
    }

    public void tick(ServerLevel level) {
        if (nodes.isEmpty()) return;
        nodes.removeIf(node -> !node.isValid(level) || node.getNetwork() != this);
        if (nodes.isEmpty()) return;

        List<IFluidHandler> pureProviders = new ArrayList<>();
        List<IFluidHandler> pureReceivers = new ArrayList<>();
        List<IFluidHandler> buffers = new ArrayList<>();

        // Set для дедупликации: один мультиблок может дать один хэндлер через несколько нод (FLUID_CONNECTOR + controller).
        // Без дедупликации один бак попадает и в buffers и в pureProviders одновременно, ломая баланс.
        Set<IFluidHandler> seenHandlers = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

        for (FluidNode node : nodes) {
            BlockPos pos = node.getPos();
            if (!level.isLoaded(pos)) continue;
            
            BlockState state = level.getBlockState(pos);
            if (!(state.getBlock() instanceof FluidPipeBlock)) continue;

            for (Direction dir : Direction.values()) {
                if (state.getValue(FluidPipeBlock.PROPERTY_BY_DIRECTION.get(dir))) {
                    BlockPos neighborPos = pos.relative(dir);
                    if (!level.isLoaded(neighborPos)) continue;
                    BlockState neighborState = level.getBlockState(neighborPos);
                    
                    if (neighborState.getBlock() instanceof FluidPipeBlock) {
                        continue;
                    }
                    
                    BlockEntity be = level.getBlockEntity(neighborPos);
                    if (be == null) continue;

                    IFluidHandler handler = level.getCapability(net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.BLOCK, neighborPos, neighborState, be, dir.getOpposite());
                    if (handler != null) {
                        if (!seenHandlers.add(handler)) continue;

                        ITankWithMode tank = null;
                        if (be instanceof ITankWithMode direct) {
                            tank = direct;
                        } else if (be instanceof IMultiblockPart part && part.getControllerPos() != null) {
                            BlockEntity ctrl = level.getBlockEntity(part.getControllerPos());
                            if (ctrl instanceof ITankWithMode ctrlTank) tank = ctrlTank;
                        }

                        if (tank != null) {
                            int m = tank.getMode();
                            if (m == 1) pureReceivers.add(handler);
                            else if (m == 2) pureProviders.add(handler);
                            else buffers.add(handler);
                        } else {
                            pureProviders.add(handler);
                            pureReceivers.add(handler);
                        }
                    }
                }
            }
        }

        Set<net.minecraft.world.level.material.Fluid> allowedFluids = determineNetworkFluids(level);
        if (allowedFluids == null) return; // Сеть содержит трубы без идентификатора! Трансфер заблокирован.

        if (transfer(level, pureProviders, pureReceivers, allowedFluids)) return;
        if (transfer(level, pureProviders, buffers, allowedFluids)) return;
        if (transfer(level, buffers, pureReceivers, allowedFluids)) return;
        balance(level, buffers, allowedFluids);
    }

    public void invalidateFluidCache() {
        this.isFluidCached = false;
    }

    @javax.annotation.Nullable
    private Set<net.minecraft.world.level.material.Fluid> determineNetworkFluids(ServerLevel level) {
        if (isFluidCached && lastNodeCount == nodes.size()) {
            return cachedFluids;
        }

        boolean hasPipes = false;
        Set<net.minecraft.world.level.material.Fluid> filters = new HashSet<>();
        
        for (FluidNode node : nodes) {
            BlockPos pos = node.getPos();
            if (!level.isLoaded(pos)) continue;
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof FluidPipeBlockEntity pipeBE) {
                hasPipes = true;
                net.minecraft.world.level.material.Fluid f = pipeBE.getFilterFluid();
                if (f == net.minecraft.world.level.material.Fluids.EMPTY) {
                    // Если хотя бы одна труба пустая, блокируем ВСЮ сеть!
                    cachedFluids = null;
                    isFluidCached = true;
                    lastNodeCount = nodes.size();
                    return null;
                }
                filters.add(f);
            }
        }
        
        if (hasPipes) {
            cachedFluids = filters;
        } else {
            cachedFluids = Collections.emptySet(); // Если труб нет вообще, разрешаем любые жидкости
        }

        isFluidCached = true;
        lastNodeCount = nodes.size();
        return cachedFluids;
    }

    private boolean transfer(ServerLevel level, List<IFluidHandler> sources, List<IFluidHandler> destinations, Set<net.minecraft.world.level.material.Fluid> allowedFluids) {
        for (IFluidHandler source : sources) {
            // Перебираем ВСЕ жидкости многосекционных источников (порты, центрифуги),
            // иначе одна жидкость в первом баке блокирует доступ ко второй
            for (FluidStack available : collectSourceCandidates(source)) {
                if (available.isEmpty() || available.getAmount() <= 0) continue;
                if (!allowedFluids.isEmpty() && !allowedFluids.contains(available.getFluid())) continue;

                if (transferFromSource(level, source, destinations, allowedFluids, available)) return true;
            }
        }
        return false;
    }

    /** Собирает список различных жидкостей, доступных для откачки из источника. */
    private List<FluidStack> collectSourceCandidates(IFluidHandler source) {
        List<FluidStack> result = new ArrayList<>();
        Set<net.minecraft.world.level.material.Fluid> seen = new HashSet<>();

        int tanks = source.getTanks();
        if (tanks > 1) {
            // Лимит на случай некорректных хендлеров с гигантским числом танков
            int limit = Math.min(tanks, 64);
            for (int i = 0; i < limit; i++) {
                FluidStack fs = source.getFluidInTank(i);
                if (!fs.isEmpty() && seen.add(fs.getFluid())) {
                    result.add(fs.copy());
                }
            }
        }
        if (result.isEmpty()) {
            // Fallback: источник без честного per-tank API
            FluidStack av = source.drain(Integer.MAX_VALUE, IFluidHandler.FluidAction.SIMULATE);
            if (!av.isEmpty()) result.add(av);
        }
        return result;
    }

    private boolean transferFromSource(ServerLevel level, IFluidHandler source, List<IFluidHandler> destinations,
                                       Set<net.minecraft.world.level.material.Fluid> allowedFluids, FluidStack available) {
        int remaining = available.getAmount();
        net.minecraft.world.level.material.Fluid fluid = available.getFluid();

        Map<IFluidHandler, Integer> validDestinations = new HashMap<>();
        long totalCapacity = 0;

        for (IFluidHandler dest : destinations) {
            if (source == dest) continue;
            int accepted = dest.fill(available.copyWithAmount(Integer.MAX_VALUE), IFluidHandler.FluidAction.SIMULATE);
            if (accepted > 0) {
                validDestinations.put(dest, accepted);
                totalCapacity += accepted;
            }
        }

        if (validDestinations.isEmpty()) return false;

        while (remaining > 0 && !validDestinations.isEmpty() && totalCapacity > 0) {
            int initialRemaining = remaining;
            long currentTotalCapacity = totalCapacity;

            Iterator<Map.Entry<IFluidHandler, Integer>> it = validDestinations.entrySet().iterator();
            while (it.hasNext() && remaining > 0) {                Map.Entry<IFluidHandler, Integer> entry = it.next();
                IFluidHandler dest = entry.getKey();
                int maxAcceptable = entry.getValue();

                long share = (long) ((double) initialRemaining * ((double) maxAcceptable / currentTotalCapacity));
                if (share <= 0) share = 1;

                int toFill = (int) Math.min(share, maxAcceptable);
                toFill = Math.min(toFill, remaining);

                if (toFill > 0) {
                    FluidStack drained = source.drain(available.copyWithAmount(toFill), IFluidHandler.FluidAction.EXECUTE);
                    if (!drained.isEmpty()) {
                        dest.fill(drained, IFluidHandler.FluidAction.EXECUTE);
                        remaining -= drained.getAmount();

                        if (shouldCheckMeltdown(drained)) {
                            if (checkMeltdown(level, drained)) return true;
                            markMeltdownChecked(drained);
                            for (FluidNode node : nodes) {
                                BlockPos nodePos = node.getPos();
                                if (level.isLoaded(nodePos)) {
                                    BlockEntity be = level.getBlockEntity(nodePos);
                                    if (be instanceof FluidPipeBlockEntity pipeBE) pipeBE.setHasFlowed(true);
                                }
                            }
                        }
                    }
                }

                int newAccepted = dest.fill(available.copyWithAmount(Integer.MAX_VALUE), IFluidHandler.FluidAction.SIMULATE);
                totalCapacity -= maxAcceptable;
                if (newAccepted > 0) {
                    entry.setValue(newAccepted);
                    totalCapacity += newAccepted;
                } else {
                    it.remove();
                }
            }

            // Защита от вечного цикла: если за полный проход не передано ни капли
            // (источник "врёт" — SIMULATE даёт, EXECUTE нет), прекращаем передачу
            if (remaining == initialRemaining) break;
        }
        return false;
    }

    private record BalanceKey(FluidStack proto) {
        @Override
        public boolean equals(Object o) {
            if (!(o instanceof BalanceKey other)) return false;
            if (proto.getFluid() == other.proto.getFluid() && FluidInfoHelper.isBlendableOilFluid(proto.getFluid())) {
                return true;
            }
            return FluidStack.isSameFluidSameComponents(proto, other.proto);
        }

        @Override
        public int hashCode() {
            if (FluidInfoHelper.isBlendableOilFluid(proto.getFluid())) {
                return Objects.hash(proto.getFluid());
            }
            return Objects.hash(
                    proto.getFluid(),
                    proto.get(com.trd.api.capabilities.ModDataComponents.WELLHEAD_FLUID_DATA.get()),
                    proto.get(com.trd.api.capabilities.ModDataComponents.FLUID_PRESSURE.get())
            );
        }
    }

    private void balance(ServerLevel level, List<IFluidHandler> buffers, Set<net.minecraft.world.level.material.Fluid> allowedFluids) {
        if (buffers.size() < 2) return;

        // Группируем баки по типу жидкости и её компонентам
        Map<BalanceKey, List<IFluidHandler>> byFluid = new HashMap<>();

        for (IFluidHandler buf : buffers) {
            FluidStack fs = buf.getFluidInTank(0);
            if (!fs.isEmpty()) {
                if (!allowedFluids.isEmpty() && !allowedFluids.contains(fs.getFluid())) continue;
                byFluid.computeIfAbsent(new BalanceKey(fs.copyWithAmount(1)), k -> new ArrayList<>()).add(buf);
            }
        }

        // Для каждой жидкости балансируем свои баки
        for (Map.Entry<BalanceKey, List<IFluidHandler>> entry : byFluid.entrySet()) {
            FluidStack typeStack = entry.getKey().proto();
            List<IFluidHandler> activeBuffers = entry.getValue();

            // Также добавляем пустые баки, которые могут принять эту жидкость
            for (IFluidHandler buf : buffers) {
                if (buf.getFluidInTank(0).isEmpty() && buf.isFluidValid(0, typeStack)) {
                    activeBuffers.add(buf);
                }
            }
            
            if (activeBuffers.size() < 2) continue;
            
            long totalFluid = 0;
            long totalCapacity = 0;
            
            for (IFluidHandler buf : activeBuffers) {
                totalFluid += buf.getFluidInTank(0).getAmount();
                totalCapacity += buf.getTankCapacity(0);
            }
            
            if (totalFluid == 0 || totalCapacity == 0) continue;
            
            final double avgRatio = (double) totalFluid / totalCapacity;
            final int DEADBAND = 5;

            List<IFluidHandler> donors    = new ArrayList<>();
            List<IFluidHandler> receivers = new ArrayList<>();

            for (IFluidHandler buf : activeBuffers) {
                int current = buf.getFluidInTank(0).getAmount();
                int target  = (int) (buf.getTankCapacity(0) * avgRatio);

                if (current > target + DEADBAND) donors.add(buf);
                else if (current < target - DEADBAND) receivers.add(buf);
            }

            for (IFluidHandler donor : donors) {
                FluidStack donorFluid = donor.getFluidInTank(0);
                if (donorFluid.isEmpty()) continue;

                int donorCap     = donor.getTankCapacity(0);
                int donorTarget  = (int) (donorCap * avgRatio);
                int donorExcess  = donorFluid.getAmount() - donorTarget;
                if (donorExcess <= 0) continue;

                for (IFluidHandler receiver : receivers) {
                    if (donorExcess <= 0) break;

                    FluidStack recFluid = receiver.getFluidInTank(0);
                    int recCap    = receiver.getTankCapacity(0);
                    int recCurrent = recFluid.isEmpty() ? 0 : recFluid.getAmount();
                    int recTarget  = (int) (recCap * avgRatio);
                    int recDeficit = recTarget - recCurrent;
                    if (recDeficit <= 0) continue;

                    int toMove = Math.min(donorExcess, recDeficit);
                    int acceptedSim = receiver.fill(donorFluid.copyWithAmount(toMove), IFluidHandler.FluidAction.SIMULATE);
                    if (acceptedSim > 0) {
                        FluidStack drained = donor.drain(donorFluid.copyWithAmount(acceptedSim), IFluidHandler.FluidAction.EXECUTE);
                        if (!drained.isEmpty()) {
                            receiver.fill(drained, IFluidHandler.FluidAction.EXECUTE);
                            donorExcess -= drained.getAmount();
                            if (shouldCheckMeltdown(drained)) {
                                if (checkMeltdown(level, drained)) return;
                                markMeltdownChecked(drained);
                            }
                        }
                    }
                }
            }
        }
    }

    private boolean shouldCheckMeltdown(FluidStack stack) {
        if (!hasCheckedMeltdown) return true;
        int tempC = FluidInfoHelper.getTemperature(stack);
        int corr = FluidInfoHelper.getCorrosivity(stack);
        return tempC > lastCheckedMaxTemp || corr > lastCheckedMaxCorr;
    }

    private void markMeltdownChecked(FluidStack stack) {
        hasCheckedMeltdown = true;
        lastCheckedMaxTemp = Math.max(lastCheckedMaxTemp, FluidInfoHelper.getTemperature(stack));
        lastCheckedMaxCorr = Math.max(lastCheckedMaxCorr, FluidInfoHelper.getCorrosivity(stack));
    }

    private void resetMeltdownCheck() {
        hasCheckedMeltdown = false;
        lastCheckedMaxTemp = Integer.MIN_VALUE;
        lastCheckedMaxCorr = Integer.MIN_VALUE;
    }

    // Balancing removed from here as it's fully replaced above.
    private boolean checkMeltdown(ServerLevel level, FluidStack stack) {
        net.minecraft.world.level.material.Fluid fluid = stack.getFluid();
        int tempC = FluidInfoHelper.getTemperature(stack);
        int corr = FluidInfoHelper.getCorrosivity(stack);

        List<BlockPos> toMelt = new ArrayList<>();
        for (FluidNode node : new ArrayList<>(nodes)) {
            BlockPos pos = node.getPos();
            if (!level.isLoaded(pos)) continue;
            BlockState state = level.getBlockState(pos);
            if (state.getBlock() instanceof FluidPipeBlock pipeBlock) {
                PipeTier tier = pipeBlock.getTier();
                if (tempC > tier.getMaxTemperature() || corr > tier.getMaxCorrosivity()) toMelt.add(pos);
            }
        }

        if (!toMelt.isEmpty()) {
            for (BlockPos pos : toMelt) {
                level.destroyBlock(pos, false);
                BlockState fluidBlock = fluid.defaultFluidState().createLegacyBlock();
                if (!fluidBlock.isAir()) level.setBlock(pos, fluidBlock, 3);
                level.playSound(null, pos, net.minecraft.sounds.SoundEvents.LAVA_EXTINGUISH, net.minecraft.sounds.SoundSource.BLOCKS, 1.0F, 1.0F);
            }
            return true;
        }
        return false;
    }

    private static int getFluidTemperatureCelsius(net.minecraft.world.level.material.Fluid fluid) {
        if (fluid == net.minecraft.world.level.material.Fluids.WATER || fluid == net.minecraft.world.level.material.Fluids.FLOWING_WATER) return 20;
        if (fluid == net.minecraft.world.level.material.Fluids.LAVA || fluid == net.minecraft.world.level.material.Fluids.FLOWING_LAVA) return 1000;
        if (fluid.getFluidType() instanceof BaseFluidType base) return base.getDisplayTemperature();
        return fluid.getFluidType().getTemperature() - 273;
    }

    public void addNode(FluidNode node) {
        node.setNetwork(this);
        this.isFluidCached = false; // состав сети изменился - фильтр жидкостей пересчитать
        nodes.add(node);
        resetMeltdownCheck();
    }

    public void removeNode(FluidNode node) {
        nodes.remove(node);
        node.setNetwork(null);
        this.isFluidCached = false; // состав сети изменился - фильтр жидкостей пересчитать
        resetMeltdownCheck();
        if (!nodes.isEmpty()) rebuildNetwork();
        else manager.removeNetwork(this);
    }

    public boolean isEmpty() { return nodes.isEmpty(); }

    private void rebuildNetwork() {
        if (nodes.isEmpty()) return;

        // Строим pos→node карту для O(1) поиска соседей (вместо O(N) перебора всех узлов)
        Map<BlockPos, FluidNode> posMap = new HashMap<>(nodes.size() * 2);
        for (FluidNode n : nodes) posMap.put(n.getPos(), n);

        Set<FluidNode> allReachableNodes = new HashSet<>();
        Queue<FluidNode> queue = new LinkedList<>();
        FluidNode startNode = nodes.iterator().next();
        queue.add(startNode);
        allReachableNodes.add(startNode);

        while (!queue.isEmpty()) {
            FluidNode current = queue.poll();
            BlockPos pos = current.getPos();
            for (Direction dir : Direction.values()) {
                BlockPos neighborPos = pos.relative(dir);
                FluidNode potentialNeighbor = posMap.get(neighborPos); // O(1) вместо O(N) цикла
                if (potentialNeighbor != null && !allReachableNodes.contains(potentialNeighbor)
                        && manager.canConnectLogically(pos, neighborPos)) {
                    allReachableNodes.add(potentialNeighbor);
                    queue.add(potentialNeighbor);
                }
            }
        }
        if (allReachableNodes.size() < nodes.size()) {
            Set<FluidNode> lostNodes = new HashSet<>(nodes);
            lostNodes.removeAll(allReachableNodes);
            nodes.removeAll(lostNodes);
            for (FluidNode lostNode : lostNodes) {
                lostNode.setNetwork(null);
                manager.reAddNode(lostNode.getPos(), this);
            }
            if (nodes.size() < 2) {
                for (FluidNode remainingNode : nodes) {
                    remainingNode.setNetwork(null);
                    manager.reAddNode(remainingNode.getPos(), this);
                }
                nodes.clear();
                manager.removeNetwork(this);
            }
        }
    }

    public void merge(FluidNetwork other) {
        if (this == other) return;
        if (other.nodes.size() > this.nodes.size()) { other.merge(this); return; }
        for (FluidNode node : other.nodes) { node.setNetwork(this); this.nodes.add(node); }
        this.isFluidCached = false; // слияние сетей - фильтр жидкостей пересчитать
        other.nodes.clear();
        manager.removeNetwork(other);
        resetMeltdownCheck();
    }

    public int getNodeCount() { return nodes.size(); }
    public Set<FluidNode> getNodes() { return nodes; }
}
