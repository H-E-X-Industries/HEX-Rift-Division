package com.trd.api.industiral.fluids.system;

import com.trd.block.entity.industrial.fluids.FluidPipeBlockEntity;
import com.google.common.collect.Sets;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.Set;

public class FluidNetworkManager extends SavedData {

    /**
     * Возвращает в сеть узлы, оставшиеся без неё (например, после слияния или
     * разбиения сетей). Без этого труба не тикает, пока игрок не перезайдёт в мир.
     * Узлы без блока-трубы удаляются из реестра, а не переподключаются.
     */
    private void selfHealNodes() {
        java.util.List<BlockPos> stranded = null;
        java.util.List<BlockPos> dead = null;
        for (FluidNode node : allNodes.values()) {
            FluidNetwork net = node.getNetwork();
            if (net != null && networks.contains(net)) {
                continue;
            }
            if (!level.isLoaded(node.getPos())) {
                continue; // разберётся при загрузке чанка
            }
            if (level.getBlockEntity(node.getPos()) == null) {
                if (dead == null) dead = new java.util.ArrayList<>();
                dead.add(node.getPos());
            } else {
                if (stranded == null) stranded = new java.util.ArrayList<>();
                stranded.add(node.getPos());
            }
        }
        if (dead != null) {
            for (BlockPos pos : dead) {
                removeNode(pos);
            }
        }
        if (stranded != null) {
            for (BlockPos pos : stranded) {
                reanchorNode(pos);
            }
            com.trd.main.MainRegistry.LOGGER.info("Fluid network self-heal: re-anchored {} stranded pipe(s).", stranded.size());
        }
    }
    private static final String DATA_NAME = "trd_fluid_networks";

    private final ServerLevel level;
    private final Long2ObjectMap<FluidNode> allNodes = new Long2ObjectOpenHashMap<>();
    private final Set<FluidNetwork> networks = Sets.newHashSet();

    public FluidNetworkManager(ServerLevel level, CompoundTag nbt) {
        this(level);
        if (nbt.contains("nodes")) {
            long[] nodePositions = nbt.getLongArray("nodes");
            for (long posLong : nodePositions) {
                allNodes.put(posLong, new FluidNode(BlockPos.of(posLong)));
            }
        }
    }

    public FluidNetworkManager(ServerLevel level) {
        this.level = level;
    }

    public static FluidNetworkManager get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(new net.minecraft.world.level.saveddata.SavedData.Factory<>(
                () -> new FluidNetworkManager(level), 
                (nbt, prov) -> new FluidNetworkManager(level, nbt), 
                null), 
                DATA_NAME
        );
    }

    public void rebuildAllNetworks() {
        networks.clear();
        for (FluidNode node : allNodes.values()) {
            node.setNetwork(null);
        }

        allNodes.values().removeIf(node -> !node.isValid(level));

        Set<FluidNode> processedNodes = new java.util.HashSet<>();

        for (FluidNode startNode : allNodes.values()) {
            if (processedNodes.contains(startNode)) {
                continue;
            }

            // Выгруженные узлы необрабатываем: к BFS их не пускает строгая
            // canConnectLogically, а одинарные сети для них создавать не нужно —
            // узел сам перестроится в reanchorNode при загрузке чанка
            // (FluidPipeBlockEntity.onLoad).
            if (!level.isLoaded(startNode.getPos())) {
                continue;
            }

            FluidNetwork newNetwork = new FluidNetwork(this);
            networks.add(newNetwork);

            java.util.Queue<FluidNode> queue = new java.util.LinkedList<>();
            queue.add(startNode);
            processedNodes.add(startNode);

            while (!queue.isEmpty()) {
                FluidNode currentNode = queue.poll();
                newNetwork.addNode(currentNode);

                for (Direction dir : Direction.values()) {
                    BlockPos neighborPos = currentNode.getPos().relative(dir);
                    if (!canConnectLogically(currentNode.getPos(), neighborPos)) {
                        continue;
                    }

                    FluidNode neighbor = allNodes.get(neighborPos.asLong());

                    if (neighbor != null && !processedNodes.contains(neighbor)) {
                        processedNodes.add(neighbor);
                        queue.add(neighbor);
                    }
                }
            }
        }
        setDirty();
    }

    public void tick() {
        // 1. Делаем копию списка сетей (new HashSet) и тикаем каждую из них.
        // Переменную в лямбде назовем 'net', чтобы точно ничего не конфликтовало.
        new java.util.HashSet<>(networks).forEach(net -> net.tick(level));

        // 2. Безопасно удаляем все пустые сети в одну строчку (без создания доп. списков)
        networks.removeIf(FluidNetwork::isEmpty);

        // 3. Самолечение: узел, выпавший из всех сетей, иначе остаётся мёртвым
        // до перезахода в мир. Возвращаем его в сеть сразу.
        // Раз в секунду достаточно: проверка дешёвая, но не критична к тику.
        if (level.getGameTime() % 20L == 0L) {
            selfHealNodes();
        }
    }

    // ==================== ЛОГИКА ДОБАВЛЕНИЯ УЗЛА ====================
    public void addNode(BlockPos pos) {
        addNode(pos, null);
    }

    private void addNode(BlockPos pos, @Nullable FluidNetwork networkToAvoid) {
        if (allNodes.containsKey(pos.asLong())) return;

        FluidNode newNode = new FluidNode(pos);
        allNodes.put(pos.asLong(), newNode);
        setDirty();

        FluidNetwork assignedNetwork = null;

        // Ищем соседей (6 сторон)
        for (Direction dir : Direction.values()) {
            BlockPos neighborPos = pos.relative(dir);
            FluidNode neighborNode = allNodes.get(neighborPos.asLong());

            if (neighborNode != null && neighborNode.getNetwork() != networkToAvoid) {
                // ПРОВЕРКА ФИЛЬТРОВ! Соединяем сети, только если жидкости совпадают (или одна пустая)
                if (canConnectLogically(pos, neighborPos)) {
                    FluidNetwork neighborNetwork = neighborNode.getNetwork();
                    if (neighborNetwork != null) {
                        if (assignedNetwork == null) {
                            assignedNetwork = neighborNetwork;
                            assignedNetwork.addNode(newNode);
                        } else if (assignedNetwork != neighborNetwork) {
                            // --- ЗАЩИТА ОТ РАЗРЫВОВ ПРИ СЛИЯНИИ ---
                            if (neighborNetwork.getNodeCount() > assignedNetwork.getNodeCount()) {
                                neighborNetwork.merge(assignedNetwork);
                                assignedNetwork = neighborNetwork; // <--- ОБЯЗАТЕЛЬНО!
                            } else {
                                assignedNetwork.merge(neighborNetwork);
                            }
                        }
                    }
                }
            }
        }

        if (assignedNetwork == null) {
            assignedNetwork = new FluidNetwork(this);
            assignedNetwork.addNode(newNode);
            networks.add(assignedNetwork);
        }
    }

    // ==================== ПРОВЕРКА ФИЛЬТРОВ И МАШИН ====================
    boolean canConnectLogically(BlockPos pos1, BlockPos pos2) {
        if (!level.isLoaded(pos1) || !level.isLoaded(pos2)) {
            // СТРОГО: соединение через выгруженный чанк запрещено.
            // Раньше здесь было true, из-за чего rebuildAllNetworks при старте сервера
            // слепо склеивал ВСЕ трубы измерения в одну гигантскую сеть, игнорируя
            // фильтры: двигатель получал сеть другой линии (лишнее потребление) или
            // сеть целиком блокировалась одной трубой без фильтра. Выгруженные узлы
            // восстановят соединения сами при загрузке чанка (reanchorNode).
            return false;
        }

        BlockEntity be1 = level.getBlockEntity(pos1);
        BlockEntity be2 = level.getBlockEntity(pos2);

        // 1. Узлами сети могут быть ТОЛЬКО трубы. Если хотя бы один из блоков не труба - логически они не соединяются в одну сеть.
        if (be1 instanceof FluidPipeBlockEntity pipe1 && be2 instanceof FluidPipeBlockEntity pipe2) {
            Direction dir = Direction.fromDelta(
                    pos2.getX() - pos1.getX(),
                    pos2.getY() - pos1.getY(),
                    pos2.getZ() - pos1.getZ()
            );
            if (dir != null && (pipe1.isSideBlocked(dir) || pipe2.isSideBlocked(dir.getOpposite()))) {
                return false;
            }
            net.minecraft.world.level.material.Fluid f1 = pipe1.getFilterFluid();
            net.minecraft.world.level.material.Fluid f2 = pipe2.getFilterFluid();
            return f1 == f2;
        }

        return false;
    }

    // ==================== УДАЛЕНИЕ УЗЛА ====================
    public void removeNode(BlockPos pos) {
        FluidNode node = allNodes.remove(pos.asLong());
        if (node == null) return;

        FluidNetwork network = node.getNetwork();
        if (network != null) {
            network.removeNode(node);
        }
        setDirty();
    }

    void reAddNode(BlockPos pos, @Nullable FluidNetwork networkToAvoid) {
        allNodes.remove(pos.asLong());
        addNode(pos, networkToAvoid);
    }

    /**
     * Гарантирует, что узел существует И подключён к сети.
     * Лечит "залипшие" узлы без сети (узел в allNodes есть, но network == null):
     * раньше проверка hasNode() блокировала их восстановление, и клапан/трубу
     * приходилось "чинить" переустановкой блока.
     */
    public void ensureNodeConnected(BlockPos pos) {
        FluidNode node = allNodes.get(pos.asLong());
        if (node == null) {
            addNode(pos);
        } else if (node.getNetwork() == null) {
            reAddNode(pos, null);
        }
    }

    /**
     * Перестраивает окружение узла при загрузке чанка (вызывается из onLoad
     * трубы/открытого клапана). В отличие от {@link #ensureNodeConnected},
     * делает это ВСЕГДА, даже если узел уже привязан к сети: rebuildAllNetworks
     * собирал сети, пока чанк был выгружен, из-за чего привязка узла могла
     * устареть. Локальная перестройка соединяет узел строго по актуальным
     * соседям и фильтрам, но не трогает остальную топологию сети.
     */
    public void reanchorNode(BlockPos pos) {
        if (!level.isLoaded(pos)) {
            return; // чанк ещё не готов — соединения пересчитает следующая загрузка
        }
        if (hasNode(pos)) {
            reAddNode(pos, null);
        } else {
            addNode(pos);
        }
    }

    public void removeNetwork(FluidNetwork network) {
        networks.remove(network);
    }

    // ==================== УТИЛИТЫ И ОТЛАДКА ====================
    public boolean hasNode(BlockPos pos) {
        return allNodes.containsKey(pos.asLong());
    }

    public void debugLog() {
        if (networks.isEmpty()) return;

        System.out.println("=== FLUID NETWORK STATUS ===");
        System.out.println("Total registered pipes (nodes): " + allNodes.size());
        System.out.println("Active networks: " + networks.size());

        int i = 1;
        for (FluidNetwork net : networks) {
            System.out.println("  Network #" + i + " | Nodes: " + net.getNodeCount());
            i++;
        }
        System.out.println("==============================");
    }

    public FluidNetwork getNetwork(BlockPos pos) {
        FluidNode node = allNodes.get(pos.asLong());
        return node != null ? node.getNetwork() : null;
    }

    @Override
    public @NotNull CompoundTag save(@NotNull CompoundTag nbt, net.minecraft.core.HolderLookup.Provider provider) {
        nbt.putLongArray("nodes", allNodes.keySet().toLongArray());
        return nbt;
    }
}
