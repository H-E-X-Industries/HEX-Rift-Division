package com.trd.api.industiral.energy;

import com.trd.block.entity.industrial.energy.ConnectorBlockEntity;
import com.trd.api.capabilities.ModCapabilities;
import com.google.common.collect.Sets;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import java.util.*;

public class EnergyNetworkManager extends SavedData {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String DATA_NAME = "trd_energy_networks";

    private final ServerLevel level;
    private final Long2ObjectMap<EnergyNode> allNodes = new Long2ObjectOpenHashMap<>();
    private final Set<EnergyNetwork> networks = Sets.newHashSet();
    private final Set<Long> removingPositions = new HashSet<>();

    public EnergyNetworkManager(ServerLevel level, CompoundTag nbt) {
        this(level);
        if (nbt.contains("nodes")) {
            long[] nodePositions = nbt.getLongArray("nodes");

            for (long posLong : nodePositions) {
                BlockPos pos = BlockPos.of(posLong);
                allNodes.put(pos.asLong(), new EnergyNode(pos));
            }
        }
    }

    public EnergyNetworkManager(ServerLevel level) {
        this.level = level;
    }

    public static EnergyNetworkManager get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(
                new net.minecraft.world.level.saveddata.SavedData.Factory<>(
                        () -> new EnergyNetworkManager(level),
                        (nbt, provider) -> new EnergyNetworkManager(level, nbt),
                        null
                ),
                DATA_NAME
        );
    }

    /**
     * Полностью перестраивает все сети.
     * Вызывается при загрузке мира, чтобы исправить любые сломанные состояния.
     */
    public void rebuildAllNetworks() {
        LOGGER.info("[NETWORK] Starting full network rebuild for dimension {}...", level.dimension().location());

        // 1. Очищаем старые сети и сбрасываем узлы
        networks.clear();
        for (EnergyNode node : allNodes.values()) {
            node.setNetwork(null);
        }

        // 2. Чистим allNodes от невалидных узлов
        int totalNodes = allNodes.size();
        allNodes.values().removeIf(node -> !node.isValid(level));
        int validNodes = allNodes.size();
        LOGGER.info("[NETWORK] Pruned node list: {} total -> {} valid.", totalNodes, validNodes);

        // 3. Используем Set для отслеживания уже обработанных узлов
        Set<EnergyNode> processedNodes = new HashSet<>();

        // 4. Проходим по очищенному allNodes
        for (EnergyNode startNode : allNodes.values()) {

            if (processedNodes.contains(startNode)) {
                continue;
            }

            EnergyNetwork newNetwork = new EnergyNetwork(this);
            networks.add(newNetwork);

            Queue<EnergyNode> queue = new LinkedList<>();
            queue.add(startNode);
            processedNodes.add(startNode);

            while (!queue.isEmpty()) {
                EnergyNode currentNode = queue.poll();
                newNetwork.addNode(currentNode);

                for (Direction dir : Direction.values()) {
                    BlockPos neighborPos = currentNode.getPos().relative(dir);
                    if (!canConnectElectrically(currentNode.getPos(), neighborPos, dir)) {
                        continue;
                    }

                    EnergyNode neighbor = allNodes.get(neighborPos.asLong());

                    if (neighbor != null && !processedNodes.contains(neighbor)) {
                        processedNodes.add(neighbor);
                        queue.add(neighbor);
                    }
                }

                // P2P-сосед через провод (ИСПРАВЛЕНО ДЛЯ МНОЖЕСТВА ПОДКЛЮЧЕНИЙ)
                if (level.isLoaded(currentNode.getPos())) {
                    BlockEntity be = level.getBlockEntity(currentNode.getPos());
                    if (be instanceof ConnectorBlockEntity connector) {
                        for (BlockPos linkedPos : connector.getConnections()) {
                            if (linkedPos != null) {
                                EnergyNode linkedNeighbor = allNodes.get(linkedPos.asLong());
                                if (linkedNeighbor != null && !processedNodes.contains(linkedNeighbor)) {
                                    processedNodes.add(linkedNeighbor);
                                    queue.add(linkedNeighbor);
                                }
                            }
                        }
                    }
                }
            }
        }

        LOGGER.info("[NETWORK] Rebuild completed. Found {} networks.", networks.size());
        setDirty();
    }

    public void tick() {
        // Итерируем по копии — tick() может удалять/добавлять узлы через verifyConnectivity(),
        // поэтому копия необходима для защиты от ConcurrentModificationException
        new HashSet<>(networks).forEach(network -> network.tick(level));
    }

    // ==================== ДОБАВЛЕНИЕ УЗЛОВ (БЕЗ РЕКУРСИИ) ====================

    public void addNode(BlockPos pos) {
        addNode(pos, null);
    }

    /**
     * Обёртка: создаёт очередь и запускает итеративную обработку.
     * Это заменяет рекурсивный вызов addNode → addNode → addNode...
     */
    private void addNode(BlockPos pos, @Nullable EnergyNetwork networkToAvoid) {
        Queue<AddNodeRequest> pendingNodes = new LinkedList<>();
        Set<Long> visited = new HashSet<>();
        pendingNodes.add(new AddNodeRequest(pos, networkToAvoid));
        visited.add(pos.asLong());

        while (!pendingNodes.isEmpty()) {
            AddNodeRequest request = pendingNodes.poll();
            addNodeInternal(request.pos, request.networkToAvoid, pendingNodes, visited);
        }
    }

    /**
     * Внутренний метод добавления одного узла.
     * Найденных "потерянных" соседей складывает в pendingNodes вместо рекурсии.
     */
    /**
     * Внутренний метод добавления одного узла.
     * Найденных "потерянных" соседей складывает в pendingNodes вместо рекурсии.
     */
    private void addNodeInternal(BlockPos pos, @Nullable EnergyNetwork networkToAvoid,
                                 Queue<AddNodeRequest> pendingNodes, Set<Long> visited) {
        long posLong = pos.asLong();

        if (removingPositions.contains(posLong)) {
            return;
        }

        // 1. Check existing node integrity; even if already in a valid network, merge any adjacent connectable networks
        EnergyNode existingNode = allNodes.get(posLong);
        if (existingNode != null) {
            EnergyNetwork existingNet = existingNode.getNetwork();
            boolean healthy = existingNet != null
                    && existingNet != networkToAvoid
                    && networks.contains(existingNet)
                    && existingNet.containsNode(existingNode)
                    && existingNode.isValid(level);

            if (healthy) {
                mergeAdjacentIntoExisting(pos, existingNet, networkToAvoid, pendingNodes, visited);
                return;
            } else {
                // Evict stale/zombie node cleanly before recreating
                if (existingNet != null) {
                    existingNet.removeNode(existingNode);
                }
                existingNode.setNetwork(null);
                allNodes.remove(posLong);
            }
        }

        // 2. Create and validate new node
        EnergyNode newNode = new EnergyNode(pos);
        if (!newNode.isValid(level)) {
            allNodes.remove(posLong);
            return;
        }

        // 3. Store node
        allNodes.put(posLong, newNode);

        // 4. Find connectable neighbors (with iterative auto-repair)
        Set<EnergyNetwork> adjacentNetworks = new HashSet<>();
        for (Direction dir : Direction.values()) {
            BlockPos neighborPos = pos.relative(dir);
            long neighborLong = neighborPos.asLong();

            if (removingPositions.contains(neighborLong)) {
                continue;
            }
            if (!canConnectElectrically(pos, neighborPos, dir)) {
                continue;
            }

            EnergyNode neighbor = allNodes.get(neighborLong);
            if (neighbor != null && (neighbor.getNetwork() == null
                    || !networks.contains(neighbor.getNetwork())
                    || !neighbor.getNetwork().containsNode(neighbor))) {
                allNodes.remove(neighborLong);
                neighbor.setNetwork(null);
                neighbor = null;
            }

            // Iterative auto-repair for missing adjacent energy blocks
            if (neighbor == null && level.isLoaded(neighborPos)) {
                BlockEntity nbe = level.getBlockEntity(neighborPos);
                boolean isEnergyBlock = nbe != null && !nbe.isRemoved() && (
                        level.getCapability(ModCapabilities.ENERGY_PROVIDER, neighborPos, null) != null ||
                        level.getCapability(ModCapabilities.ENERGY_RECEIVER, neighborPos, null) != null ||
                        level.getCapability(ModCapabilities.ENERGY_CONNECTOR, neighborPos, null) != null);

                if (isEnergyBlock) {
                    if (visited.add(neighborLong)) {
                        pendingNodes.add(new AddNodeRequest(neighborPos, null));
                    }
                    continue;
                }
            }

            // Standard network discovery
            if (neighbor != null && neighbor.getNetwork() != null) {
                if (neighbor.getNetwork() != networkToAvoid) {
                    adjacentNetworks.add(neighbor.getNetwork());
                }
            }
        }

        // ============================================================
        // 4.5 [НОВОЕ] P2P-ПРОВОД: виртуальный сосед через коннектор (ИСПРАВЛЕНО ДЛЯ МНОЖЕСТВА ПОДКЛЮЧЕНИЙ)
        // ============================================================
        if (level.isLoaded(pos)) {
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof ConnectorBlockEntity connector) {
                for (BlockPos linkedPos : connector.getConnections()) {
                    if (linkedPos != null) {
                        long linkedLong = linkedPos.asLong();
                        EnergyNode linkedNeighbor = allNodes.get(linkedLong);

                        if (linkedNeighbor == null) {
                            if (level.isLoaded(linkedPos)) {
                                BlockEntity linkedBe = level.getBlockEntity(linkedPos);
                                if (linkedBe instanceof ConnectorBlockEntity) {
                                    if (visited.add(linkedLong)) {
                                        pendingNodes.add(new AddNodeRequest(linkedPos, null));
                                    }
                                }
                            }
                        } else if (linkedNeighbor.getNetwork() != null) {
                            if (linkedNeighbor.getNetwork() != networkToAvoid) {
                                adjacentNetworks.add(linkedNeighbor.getNetwork());
                            }
                        }
                    }
                }
            }
        }
        // ============================================================

        // 5. Слияние или создание сети
        if (adjacentNetworks.isEmpty()) {
            EnergyNetwork newNetwork = new EnergyNetwork(this);
            networks.add(newNetwork);
            newNetwork.addNode(newNode);
        } else {
            Iterator<EnergyNetwork> it = adjacentNetworks.iterator();
            EnergyNetwork main = it.next();
            main.addNode(newNode);

            while (it.hasNext()) {
                EnergyNetwork next = it.next();

                // ИСПРАВЛЕНИЕ: Безопасное слияние, предотвращающее появление сетей-призраков!
                // Если соседняя сеть больше, она поглощает нашу, и МЫ ДОЛЖНЫ обновить ссылку main,
                // чтобы продолжить впитывать остальные блоки в выжившую сеть.
                if (next.getNodeCount() > main.getNodeCount()) {
                    next.merge(main);
                    main = next; // <-- Эта строчка спасает всю сеть
                } else {
                    main.merge(next);
                }
            }
        }
        setDirty();
    }

    /**
     * Контейнер для параметров отложенного добавления узла.
     */
    private record AddNodeRequest(BlockPos pos, @Nullable EnergyNetwork networkToAvoid) {}

    /**
     * Merges any adjacent connectable networks (and repairs missing adjacent nodes) into an already-healthy node's network.
     * Prevents two adjacent valid energy blocks from ever staying stranded in separate networks.
     */
    private void mergeAdjacentIntoExisting(BlockPos pos, EnergyNetwork currentNet, @Nullable EnergyNetwork networkToAvoid,
                                           Queue<AddNodeRequest> pendingNodes, Set<Long> visited) {
        EnergyNetwork main = currentNet;
        boolean mergedAny = false;

        for (Direction dir : Direction.values()) {
            BlockPos neighborPos = pos.relative(dir);
            long neighborLong = neighborPos.asLong();
            if (removingPositions.contains(neighborLong)) {
                continue;
            }
            if (!canConnectElectrically(pos, neighborPos, dir)) {
                continue;
            }

            EnergyNode neighbor = allNodes.get(neighborLong);
            if (neighbor != null && (neighbor.getNetwork() == null
                    || !networks.contains(neighbor.getNetwork())
                    || !neighbor.getNetwork().containsNode(neighbor))) {
                allNodes.remove(neighborLong);
                neighbor.setNetwork(null);
                neighbor = null;
            }

            if (neighbor == null && level.isLoaded(neighborPos)) {
                BlockEntity nbe = level.getBlockEntity(neighborPos);
                boolean isEnergyBlock = nbe != null && !nbe.isRemoved() && (
                        level.getCapability(ModCapabilities.ENERGY_PROVIDER, neighborPos, null) != null ||
                        level.getCapability(ModCapabilities.ENERGY_RECEIVER, neighborPos, null) != null ||
                        level.getCapability(ModCapabilities.ENERGY_CONNECTOR, neighborPos, null) != null);
                if (isEnergyBlock && visited.add(neighborLong)) {
                    pendingNodes.add(new AddNodeRequest(neighborPos, null));
                }
                continue;
            }

            if (neighbor != null && neighbor.getNetwork() != null
                    && neighbor.getNetwork() != main
                    && neighbor.getNetwork() != networkToAvoid) {
                EnergyNetwork other = neighbor.getNetwork();
                if (other.getNodeCount() > main.getNodeCount()) {
                    other.merge(main);
                    main = other;
                } else {
                    main.merge(other);
                }
                mergedAny = true;
            }
        }

        if (level.isLoaded(pos)) {
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof ConnectorBlockEntity connector) {
                for (BlockPos linkedPos : connector.getConnections()) {
                    if (linkedPos == null) continue;
                    long linkedLong = linkedPos.asLong();
                    EnergyNode linked = allNodes.get(linkedLong);
                    if (linked != null && linked.getNetwork() != null
                            && linked.getNetwork() != main
                            && linked.getNetwork() != networkToAvoid) {
                        EnergyNetwork other = linked.getNetwork();
                        if (other.getNodeCount() > main.getNodeCount()) {
                            other.merge(main);
                            main = other;
                        } else {
                            main.merge(other);
                        }
                        mergedAny = true;
                    }
                }
            }
        }

        if (mergedAny) {
            setDirty();
        }
    }

    // ==================== УДАЛЕНИЕ / ПЕРЕДОБАВЛЕНИЕ ====================

    public void removeNode(BlockPos pos) {
        long posLong = pos.asLong();
        if (!removingPositions.add(posLong)) {
            return;
        }
        try {
            EnergyNode node = allNodes.remove(posLong);
            if (node == null) {
                return;
            }

            EnergyNetwork network = node.getNetwork();
            if (network != null) {
                network.removeNode(node);
            }

            setDirty();
        } finally {
            removingPositions.remove(posLong);
        }
    }

    /**
     * Called by EnergyNetwork.tick() when pruning an invalid/removed node so it is never left
     * as a zombie entry in allNodes.
     */
    void pruneDeadNode(BlockPos pos, EnergyNode deadNode) {
        long posLong = pos.asLong();
        EnergyNode current = allNodes.get(posLong);
        if (current == deadNode) {
            allNodes.remove(posLong);
            setDirty();
        }
    }

    void reAddNode(BlockPos pos, @Nullable EnergyNetwork networkToAvoid) {
        long posLong = pos.asLong();
        if (removingPositions.contains(posLong)) {
            return;
        }
        EnergyNode node = allNodes.get(posLong);
        if (node != null) {
            node.setNetwork(null);
        }

        allNodes.remove(posLong);
        addNode(pos, networkToAvoid);
    }

    /**
     * Refreshes connectivity for a block position: prunes it if no longer a valid energy block,
     * or registers/re-merges it with all adjacent connectable energy nodes immediately.
     */
    public void refreshNode(BlockPos pos) {
        if (!level.isLoaded(pos)) {
            return;
        }
        level.invalidateCapabilities(pos);
        EnergyNode probe = new EnergyNode(pos);
        if (!probe.isValid(level)) {
            removeNode(pos);
            return;
        }
        addNode(pos);
    }

    public void ensureNodeConnected(BlockPos pos) {
        if (!level.isLoaded(pos)) {
            return;
        }
        EnergyNode existing = allNodes.get(pos.asLong());
        if (existing != null && existing.getNetwork() != null
                && networks.contains(existing.getNetwork())
                && existing.getNetwork().containsNode(existing)) {
            for (Direction dir : Direction.values()) {
                BlockPos nPos = pos.relative(dir);
                EnergyNode nNode = allNodes.get(nPos.asLong());
                if (nNode != null && nNode.getNetwork() != existing.getNetwork()
                        && canConnectElectrically(pos, nPos, dir)) {
                    addNode(pos);
                    return;
                }
            }
            return;
        }
        addNode(pos);
    }

    // ==================== СОХРАНЕНИЕ ====================

    @Override
    public CompoundTag save(CompoundTag nbt, net.minecraft.core.HolderLookup.Provider provider) {
        long[] nodePositions = allNodes.keySet().toLongArray();
        nbt.putLongArray("nodes", nodePositions);
        return nbt;
    }

    // ==================== УТИЛИТЫ ====================

    public boolean canConnectElectrically(BlockPos pos1, BlockPos pos2, Direction dir) {
        if (!level.isLoaded(pos1) || !level.isLoaded(pos2)) {
            // Если чанк выгружен, мы не можем прочитать BlockEntity. 
            // Разрешаем соединение условно, чтобы не разорвать выгруженную сеть.
            return true;
        }

        boolean can1 = checkConnection(pos1, dir);
        boolean can2 = checkConnection(pos2, dir.getOpposite());

        return can1 && can2;
    }

    private boolean checkConnection(BlockPos pos, Direction side) {
        if (removingPositions.contains(pos.asLong())) {
            return false;
        }
        if (level.getBlockState(pos).isAir()) {
            return false;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || be.isRemoved()) {
            return false;
        }

        // Проверяем Connector
        IEnergyConnector connCap = level.getCapability(ModCapabilities.ENERGY_CONNECTOR, pos, side);
        if (connCap != null) {
            return connCap.canConnectEnergy(side);
        }

        // Проверяем Provider
        IEnergyProvider provCap = level.getCapability(ModCapabilities.ENERGY_PROVIDER, pos, side);
        if (provCap != null) {
            return provCap.canConnectEnergy(side);
        }

        // Проверяем Receiver
        IEnergyReceiver recCap = level.getCapability(ModCapabilities.ENERGY_RECEIVER, pos, side);
        if (recCap != null) {
            return recCap.canConnectEnergy(side);
        }

        return false;
    }

    public boolean hasNode(BlockPos pos) { return allNodes.containsKey(pos.asLong()); }
    public EnergyNode getNode(BlockPos pos) { return allNodes.get(pos.asLong()); }
    void addNetwork(EnergyNetwork network) { networks.add(network); }
    void removeNetwork(EnergyNetwork network) { networks.remove(network); }
    public ServerLevel getLevel() {
        return this.level;
    }

    // ==================== P2P ФИКС ====================
    public void mergeP2PConnections(BlockPos pos, Set<BlockPos> connections) {
        EnergyNode thisNode = allNodes.get(pos.asLong());
        if (thisNode == null || thisNode.getNetwork() == null) return;

        EnergyNetwork mainNetwork = thisNode.getNetwork();

        for (BlockPos linkedPos : connections) {
            EnergyNode linkedNode = allNodes.get(linkedPos.asLong());
            if (linkedNode != null && linkedNode.getNetwork() != null) {
                EnergyNetwork linkedNetwork = linkedNode.getNetwork();
                if (mainNetwork != linkedNetwork) {
                    if (linkedNetwork.getNodeCount() > mainNetwork.getNodeCount()) {
                        linkedNetwork.merge(mainNetwork);
                        mainNetwork = linkedNetwork;
                    } else {
                        mainNetwork.merge(linkedNetwork);
                    }
                }
            }
        }
    }

    // ==================== ПРОВЕРКА ПРЕПЯТСТВИЙ ПРИ УСТАНОВКЕ БЛОКОВ ====================

    public boolean isBlockObstructingAnyWire(BlockPos placedPos) {
        return isBlockObstructingAnyWire(net.minecraft.world.phys.shapes.Shapes.block(), placedPos);
    }

    public boolean isBlockObstructingAnyWire(net.minecraft.world.phys.shapes.VoxelShape shape, BlockPos placedPos) {
        if (shape.isEmpty()) return false;
        
        AABB blockBox = shape.bounds().move(placedPos);

        for (EnergyNode node : allNodes.values()) {
            BlockPos startPos = node.getPos();

            if (startPos.distSqr(placedPos) > 1024) continue;
            if (!level.isLoaded(startPos)) continue;

            BlockEntity be = level.getBlockEntity(startPos);
            if (be instanceof ConnectorBlockEntity connector) {
                for (BlockPos endPos : connector.getConnections()) {
                    if (startPos.asLong() < endPos.asLong()) {
                        AABB wireBox = new AABB(startPos).minmax(new AABB(endPos)).inflate(0.5);
                        if (wireBox.intersects(blockBox)) {
                            if (wireIntersectsShape(connector, endPos, shape, placedPos)) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    private boolean wireIntersectsShape(ConnectorBlockEntity startBe, BlockPos endPos, net.minecraft.world.phys.shapes.VoxelShape blockShape, BlockPos placedPos) {
        if (!level.isLoaded(endPos)) return false;
        BlockEntity be = level.getBlockEntity(endPos);
        if (!(be instanceof ConnectorBlockEntity endBe)) return false;

        Vec3 start = startBe.getWireAttachmentPoint();
        Vec3 end = endBe.getWireAttachmentPoint();

        com.trd.util.CatenaryHelper.CatenaryData data = com.trd.util.CatenaryHelper.compute(start, end);
        
        double distance = start.distanceTo(end);
        int segments = Math.max(12, (int) (distance * 3));
        Vec3 prev = start;

        for (int i = 1; i <= segments; i++) {
            Vec3 current = data.getPoint((double) i / segments);
            if (blockShape.clip(prev, current, placedPos) != null) {
                return true;
            }
            prev = current;
        }
        return false;
    }
}
