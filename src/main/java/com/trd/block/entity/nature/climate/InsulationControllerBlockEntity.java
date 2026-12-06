package com.trd.block.entity.nature.climate;

import com.trd.api.nature.climate.system.HeatSourceRegistry;
import com.trd.api.nature.climate.system.IHeatSource;
import com.trd.block.entity.ModBlockEntities;
import com.trd.block.basic.climate.InsulationControllerBlock;
import com.trd.api.nature.climate.system.room.AirtightHelper;
import com.trd.api.nature.climate.system.room.SealedRoom;
import com.trd.api.nature.climate.system.room.SealedRoomManager;
import com.trd.api.nature.climate.system.room.ThermalStateStore;
import com.trd.api.nature.climate.system.room.ValidationResult;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

import java.util.HashSet;
import java.util.Set;

/**
 * BlockEntity контроллера термоизоляции (Tier 1 Bounding Box).
 * Хранит координаты куба, проверяет герметичность внешней оболочки (6 граней),
 * рассчитывает тепловой баланс источников тепла/холода внутри помещения и поддерживает
 * стабильную температуру воздуха.
 */
public class InsulationControllerBlockEntity extends BlockEntity implements SealedRoom {

    public static final int MIN_SIZE = 2;
    public static final int MAX_SIZE = 48;
    private static final float AIR_HEAT_CAPACITY = 0.04f;
    private static final float BASELINE_TEMP = 20.0f; // Базовая комнатная комфортная температура

    private BlockPos cornerA;
    private BlockPos cornerB;
    private boolean isSealed = false;
    private int volume = 0;
    private float roomTemperature = BASELINE_TEMP;
    private AABB interiorBox;
    private int tickCounter = 0;

    // Кеш позиций источников тепла/холода внутри комнаты для оптимизации тика
    private final Set<BlockPos> cachedThermalSources = new HashSet<>();
    private int scanCooldown = 0;
    private boolean lastLeakIsDoor = false;
    private int lastBreachArea = 0;

    public InsulationControllerBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.INSULATION_CONTROLLER_BE.get(), pos, state);
    }

    @Override
    public BlockPos getControllerPos() {
        return this.worldPosition;
    }

    @Override
    public AABB getInteriorBox() {
        return this.interiorBox;
    }

    @Override
    public int getVolume() {
        return this.volume;
    }

    @Override
    public float getRoomTemperature() {
        return this.roomTemperature;
    }

    @Override
    public boolean isSealed() {
        return this.isSealed;
    }

    @Override
    public boolean isStructureValid() {
        return this.isSealed || (this.cornerA != null && this.cornerB != null && this.volume > 0);
    }

    @Override
    public boolean hasLeak() {
        return !this.isSealed && this.cornerA != null && this.cornerB != null;
    }

    @Override
    public boolean isBoundary(BlockPos pos) {
        if (cornerA == null || cornerB == null) return false;
        int minX = Math.min(cornerA.getX(), cornerB.getX());
        int minY = Math.min(cornerA.getY(), cornerB.getY());
        int minZ = Math.min(cornerA.getZ(), cornerB.getZ());
        int maxX = Math.max(cornerA.getX(), cornerB.getX());
        int maxY = Math.max(cornerA.getY(), cornerB.getY());
        int maxZ = Math.max(cornerA.getZ(), cornerB.getZ());

        int px = pos.getX();
        int py = pos.getY();
        int pz = pos.getZ();

        boolean inShellX = px >= minX - 1 && px <= maxX + 1;
        boolean inShellY = py >= minY - 1 && py <= maxY + 1;
        boolean inShellZ = pz >= minZ - 1 && pz <= maxZ + 1;

        if (!inShellX || !inShellY || !inShellZ) return false;

        // Находится на одной из 6 граней
        return px == minX - 1 || px == maxX + 1 ||
               py == minY - 1 || py == maxY + 1 ||
               pz == minZ - 1 || pz == maxZ + 1;
    }

    /**
     * Валидация и герметизация помещения по его внутренним граням (Interior Bounds).
     * Две точки определяют внутренний объем воздуха комнаты (от пола до потолка, от стены до стены).
     * Проверяется герметичность внешней оболочки (пол под комнатой, потолок над комнатой и 4 стены вокруг нее).
     */
    public ValidationResult validateAndSeal(ServerLevel level, BlockPos oppositeCorner, Player player) {
        int minX = Math.min(worldPosition.getX(), oppositeCorner.getX());
        int minY = Math.min(worldPosition.getY(), oppositeCorner.getY());
        int minZ = Math.min(worldPosition.getZ(), oppositeCorner.getZ());
        int maxX = Math.max(worldPosition.getX(), oppositeCorner.getX());
        int maxY = Math.max(worldPosition.getY(), oppositeCorner.getY());
        int maxZ = Math.max(worldPosition.getZ(), oppositeCorner.getZ());

        int dx = maxX - minX + 1;
        int dy = maxY - minY + 1;
        int dz = maxZ - minZ + 1;

        if (dx < MIN_SIZE || dy < MIN_SIZE || dz < MIN_SIZE) {
            return ValidationResult.fail("Помещение слишком мало! Минимальный размер помещения: 2x2x2 блока.");
        }

        if (dx > MAX_SIZE || dy > MAX_SIZE || dz > MAX_SIZE) {
            return ValidationResult.fail("Помещение слишком велико! Максимальный размер стороны: 48 блоков.");
        }

        this.cornerA = this.worldPosition;
        this.cornerB = oppositeCorner.immutable();

        // Проверяем внешнюю оболочку комнаты на герметичность
        LeakInfo leak = findFirstLeak(level);
        if (leak != null) {
            BlockState leakState = level.getBlockState(leak.pos());
            return ValidationResult.leak(leak.pos(), leakState);
        }

        // Все грани оболочки герметичны!
        if (!this.isSealed) {
            this.roomTemperature = com.trd.api.nature.climate.system.calculation.TemperatureCalculator.calculateOutdoorAmbient(level, worldPosition);
        }
        this.isSealed = true;
        this.volume = dx * dy * dz;
        this.interiorBox = new AABB(minX, minY, minZ, maxX + 1, maxY + 1, maxZ + 1);

        // Обновляем визуальное состояние блока
        level.setBlock(worldPosition, getBlockState().setValue(InsulationControllerBlock.SEALED, true), 3);

        // Регистрируем в глобальном менеджере
        SealedRoomManager.register(level, worldPosition, this);

        // Первичное сканирование внутренних источников тепла
        rescanInteriorThermalSources(level);

        setChanged();
        level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        return ValidationResult.success(this.volume);
    }

    public BlockPos getCornerA() {
        return cornerA;
    }

    public BlockPos getCornerB() {
        return cornerB;
    }

    public record LeakInfo(BlockPos pos, boolean isDoor, String blockName) {}

    /** Максимум пробоин, которые считаются поштучно; дальше комната считается открытой. */
    private static final int MAX_BREACHES = 64;

    /** Итог одного прохода по оболочке: суммарная площадь пробоин и первая из них. */
    public record BreachInfo(int area, @Nullable BlockPos firstPos, boolean firstIsDoor, boolean hasDoor) {}

    /** Счётчик пробоин: площадь считается вместе, без отдельной обработки каждого блока. */
    private static final class BreachCounter {
        int area = 0;
        BlockPos firstPos;
        boolean firstDoor;
        boolean hasDoor;

        void add(BlockPos pos, boolean door) {
            if (area == 0) {
                firstPos = pos.immutable();
                firstDoor = door;
            }
            area++;
            hasDoor |= door;
        }

        boolean full() {
            return area >= MAX_BREACHES;
        }
    }

    /**
     * Один проход по всей оболочке комнаты: считает все пробоины вместе.
     * <p>
     * Работа ограничена {@link #MAX_BREACHES}: если стены снесли целиком,
     * проход остановится на пределе и не будет считать каждый блок отдельно.
     * Именно поэтому обрушенное здание не съедает TPS.
     */
    public BreachInfo scanBreaches(Level level) {
        if (cornerA == null || cornerB == null) {
            return new BreachInfo(0, null, false, false);
        }

        int minX = Math.min(cornerA.getX(), cornerB.getX());
        int minY = Math.min(cornerA.getY(), cornerB.getY());
        int minZ = Math.min(cornerA.getZ(), cornerB.getZ());
        int maxX = Math.max(cornerA.getX(), cornerB.getX());
        int maxY = Math.max(cornerA.getY(), cornerB.getY());
        int maxZ = Math.max(cornerA.getZ(), cornerB.getZ());

        BlockPos.MutableBlockPos checkPos = new BlockPos.MutableBlockPos();
        BreachCounter counter = new BreachCounter();

        // пол и потолок
        for (int x = minX - 1; x <= maxX + 1 && !counter.full(); x++) {
            for (int z = minZ - 1; z <= maxZ + 1 && !counter.full(); z++) {
                checkBreach(level, checkPos.set(x, minY - 1, z), counter);
                checkBreach(level, checkPos.set(x, maxY + 1, z), counter);
            }
        }
        // стены по X
        for (int y = minY; y <= maxY && !counter.full(); y++) {
            for (int z = minZ - 1; z <= maxZ + 1 && !counter.full(); z++) {
                checkBreach(level, checkPos.set(minX - 1, y, z), counter);
                checkBreach(level, checkPos.set(maxX + 1, y, z), counter);
            }
        }
        // стены по Z
        for (int y = minY; y <= maxY && !counter.full(); y++) {
            for (int x = minX; x <= maxX && !counter.full(); x++) {
                checkBreach(level, checkPos.set(x, y, minZ - 1), counter);
                checkBreach(level, checkPos.set(x, y, maxZ + 1), counter);
            }
        }

        return new BreachInfo(counter.area, counter.firstPos, counter.firstDoor, counter.hasDoor);
    }

    private static void checkBreach(Level level, BlockPos.MutableBlockPos pos, BreachCounter counter) {
        BlockState state = level.getBlockState(pos);
        if (!AirtightHelper.isAirtight(state, level, pos)) {
            counter.add(pos, isDoorOrTrapdoor(state));
        }
    }

    /**
     * Первая пробоина оболочки (для HUD и сообщений).
     */
    @Nullable
    public LeakInfo findFirstLeak(Level level) {
        BreachInfo breach = scanBreaches(level);
        if (breach.firstPos() == null) {
            return null;
        }
        BlockState state = level.getBlockState(breach.firstPos());
        return new LeakInfo(breach.firstPos(), breach.firstIsDoor(),
                state.isAir() ? "Air" : state.getBlock().getName().getString());
    }

    private static boolean isDoorOrTrapdoor(BlockState state) {
        return state.getBlock() instanceof DoorBlock || state.getBlock() instanceof TrapDoorBlock;
    }

    /**
     * Формирует лаконичный статус герметичности для HUD / действия игрока.
     */
    public Component getStatusComponent(Level level) {
        if (cornerA == null || cornerB == null) {
            return Component.literal("§eПомещение не настроено. Используйте отвертку для разметки.");
        }

        LeakInfo leak = findFirstLeak(level);
        if (leak != null) {
            if (leak.isDoor()) {
                return Component.literal(String.format(
                        Locale.ROOT,
                        "§cПомещение не герметично! Открыта дверь в [%d, %d, %d]",
                        leak.pos().getX(), leak.pos().getY(), leak.pos().getZ()
                ));
            } else {
                return Component.literal(String.format(
                        Locale.ROOT,
                        "§cПомещение не герметично! Разгерметизация в [%d, %d, %d]",
                        leak.pos().getX(), leak.pos().getY(), leak.pos().getZ()
                ));
            }
        }

        return Component.literal(String.format(
                Locale.ROOT,
                "§aПомещение герметично. Объем: %d бл.",
                this.volume
        ));
    }

    /**
     * Повторная автоматическая герметизация помещения при устранении всех утечек.
     */
    public void reseal(ServerLevel level) {
        if (this.isSealed || cornerA == null || cornerB == null) return;
        this.isSealed = true;
        int minX = Math.min(cornerA.getX(), cornerB.getX());
        int minY = Math.min(cornerA.getY(), cornerB.getY());
        int minZ = Math.min(cornerA.getZ(), cornerB.getZ());
        int maxX = Math.max(cornerA.getX(), cornerB.getX());
        int maxY = Math.max(cornerA.getY(), cornerB.getY());
        int maxZ = Math.max(cornerA.getZ(), cornerB.getZ());
        int dx = maxX - minX + 1;
        int dy = maxY - minY + 1;
        int dz = maxZ - minZ + 1;
        this.volume = dx * dy * dz;
        this.interiorBox = new AABB(minX, minY, minZ, maxX + 1, maxY + 1, maxZ + 1);

        level.setBlock(worldPosition, getBlockState().setValue(InsulationControllerBlock.SEALED, true), 3);
        SealedRoomManager.register(level, worldPosition, this);
        rescanInteriorThermalSources(level);
        setChanged();
        level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
    }

    /**
     * Быстрая фоновая проверка целостности оболочки комнаты.
     * Если герметичность нарушена (пробит блок, открыта дверь), комната разгерметизируется.
     */
    public boolean checkShellIntegrity(ServerLevel level) {
        if (!isSealed || cornerA == null || cornerB == null) {
            return false;
        }
        LeakInfo leak = findFirstLeak(level);
        if (leak != null) {
            breakSeal(level);
            return false;
        }
        return true;
    }

    /**
     * Разгерметизация помещения.
     */
    public void breakSeal(ServerLevel level) {
        if (!this.isSealed) return;
        this.isSealed = false;
        level.setBlock(worldPosition, getBlockState().setValue(InsulationControllerBlock.SEALED, false), 3);
        // Сохраняем комнату в менеджере: статус разгерметизации с медленным остыванием
        SealedRoomManager.register(level, worldPosition, this);
        setChanged();
        level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
    }

    /**
     * Сканирование источников тепла и холода внутри комнаты.
     */
    private void rescanInteriorThermalSources(ServerLevel level) {
        cachedThermalSources.clear();
        if (interiorBox == null) return;

        int minX = (int) Math.floor(interiorBox.minX);
        int minY = (int) Math.floor(interiorBox.minY);
        int minZ = (int) Math.floor(interiorBox.minZ);
        int maxX = (int) Math.floor(interiorBox.maxX);
        int maxY = (int) Math.floor(interiorBox.maxY);
        int maxZ = (int) Math.floor(interiorBox.maxZ);

        BlockPos.MutableBlockPos checkPos = new BlockPos.MutableBlockPos();
        // Пустые секции чанка пропускаются целиком, а чанки не грузятся принудительно.
        net.minecraft.world.level.chunk.LevelChunk cachedChunk = null;
        int cachedChunkX = Integer.MIN_VALUE;
        int cachedChunkZ = Integer.MIN_VALUE;
        for (int x = minX; x < maxX; x++) {
            for (int y = minY; y < maxY; y++) {
                int z = minZ;
                while (z < maxZ) {
                    int chunkX = x >> 4;
                    int chunkZ = z >> 4;
                    if (chunkX != cachedChunkX || chunkZ != cachedChunkZ) {
                        cachedChunkX = chunkX;
                        cachedChunkZ = chunkZ;
                        cachedChunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
                    }
                    net.minecraft.world.level.chunk.LevelChunkSection section = cachedChunk == null
                            ? null
                            : cachedChunk.getSection(level.getSectionIndex(y));
                    if (section == null || section.hasOnlyAir()) {
                        z = (((z >> 4) << 4) + 15) + 1;
                        continue;
                    }
                    checkPos.set(x, y, z);
                    if (isThermalSource(level, checkPos)) {
                        cachedThermalSources.add(checkPos.immutable());
                        ThermalStateStore.activateIfPassive(level, checkPos);
                    }
                    z++;
                }
            }
        }

        // Оболочка комнаты: источник, поставленный в стену/пол/потолок, тоже считается
        // оказавшимся в герметичном помещении (иначе это лазейка для бесплатной лавы).
        for (int x = minX - 1; x <= maxX + 1; x++) {
            for (int z = minZ - 1; z <= maxZ + 1; z++) {
                checkPos.set(x, minY - 1, z);
                ThermalStateStore.activateIfPassive(level, checkPos);
                checkPos.set(x, maxY + 1, z);
                ThermalStateStore.activateIfPassive(level, checkPos);
            }
        }
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ - 1; z <= maxZ + 1; z++) {
                checkPos.set(minX - 1, y, z);
                ThermalStateStore.activateIfPassive(level, checkPos);
                checkPos.set(maxX + 1, y, z);
                ThermalStateStore.activateIfPassive(level, checkPos);
            }
            for (int x = minX; x <= maxX; x++) {
                checkPos.set(x, y, minZ - 1);
                ThermalStateStore.activateIfPassive(level, checkPos);
                checkPos.set(x, y, maxZ + 1);
                ThermalStateStore.activateIfPassive(level, checkPos);
            }
        }
    }

    /**
     * Является ли блок источником тепла/холода для объёмного нагрева комнаты.
     * <p>
     * Работает на едином {@link HeatSourceRegistry}: ванильные
     * источники — по состоянию блока, приборы мода — по блок-сущности
     * {@link IHeatSource}.
     */
    private static boolean isThermalSource(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (HeatSourceRegistry.usesBlockEntity(state.getBlock())
                && level.getBlockEntity(pos) instanceof IHeatSource) {
            return true;
        }
        return HeatSourceRegistry.resolveState(state) != null;
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, InsulationControllerBlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }

        be.tickCounter++;

        // 1 раз в секунду (20 тиков)
        if (be.tickCounter % 20 == 0) {
            // Проверка целостности и авто-герметизация
            if (be.cornerA != null && be.cornerB != null) {
                // One pass over the shell: every breach is summed into one area.
                BreachInfo breach = be.scanBreaches(serverLevel);
                if (be.isSealed) {
                    if (breach.area() > 0) {
                        be.lastLeakIsDoor = breach.firstIsDoor();
                        be.lastBreachArea = breach.area();
                        be.breakSeal(serverLevel);
                    }
                } else if (breach.area() == 0) {
                    be.reseal(serverLevel);
                } else {
                    be.lastLeakIsDoor = breach.firstIsDoor();
                    be.lastBreachArea = breach.area();
                }
            }

            if (be.isStructureValid()) {
                // Убеждаемся, что комната зарегистрирована в менеджере (например, после прогрузки чанка)
                SealedRoomManager.register(level, be.worldPosition, be);

                // Физика климата с учетом теплоемкости объема воздуха и пассивного микроклимата (10-500 бл)
                float ambientTemp = com.trd.api.nature.climate.system.calculation.TemperatureCalculator.calculateOutdoorAmbient(serverLevel, be.worldPosition);

                if (be.isSealed) {
                    // Каждые 60 тиков обновляем кеш источников внутри комнаты
                    if (be.scanCooldown++ > 3) {
                        be.scanCooldown = 0;
                        be.rescanInteriorThermalSources(serverLevel);
                    }

                    be.roomTemperature = com.trd.api.nature.climate.system.room.RoomClimateHelper.updateRoomTemperature(
                            be.roomTemperature, ambientTemp, be.volume, serverLevel, be.cachedThermalSources
                    );
                } else {
                    // Разгерметизация: утечка тепла в окружающую среду с учетом сквозняка через открытую дверь
                    be.roomTemperature = com.trd.api.nature.climate.system.room.RoomClimateHelper.updateBreachedRoomTemperature(
                            be.roomTemperature, ambientTemp, be.volume, be.lastBreachArea, be.lastLeakIsDoor
                    );
                }

                be.setChanged();
                level.sendBlockUpdated(be.worldPosition, be.getBlockState(), be.getBlockState(), 3);
            }
        }
    }

    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = new CompoundTag();
        saveAdditional(tag, registries);
        return tag;
    }

    @Override
    public void onLoad() {
        super.onLoad();
        if (level != null && !level.isClientSide() && isStructureValid() && interiorBox != null) {
            SealedRoomManager.register(level, worldPosition, this);
        }
    }

    public void onRemoved() {
        if (level != null && isSealed) {
            SealedRoomManager.unregister(level, worldPosition);
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putBoolean("isSealed", this.isSealed);
        tag.putInt("volume", this.volume);
        tag.putFloat("roomTemp", this.roomTemperature);

        if (cornerA != null) {
            tag.putLong("cornerA", cornerA.asLong());
        }
        if (cornerB != null) {
            tag.putLong("cornerB", cornerB.asLong());
        }
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        this.isSealed = tag.getBoolean("isSealed");
        this.volume = tag.getInt("volume");
        if (tag.contains("roomTemp")) {
            this.roomTemperature = tag.getFloat("roomTemp");
        }

        if (tag.contains("cornerA") && tag.contains("cornerB")) {
            this.cornerA = BlockPos.of(tag.getLong("cornerA"));
            this.cornerB = BlockPos.of(tag.getLong("cornerB"));

            int minX = Math.min(cornerA.getX(), cornerB.getX());
            int minY = Math.min(cornerA.getY(), cornerB.getY());
            int minZ = Math.min(cornerA.getZ(), cornerB.getZ());
            int maxX = Math.max(cornerA.getX(), cornerB.getX());
            int maxY = Math.max(cornerA.getY(), cornerB.getY());
            int maxZ = Math.max(cornerA.getZ(), cornerB.getZ());

            this.interiorBox = new AABB(minX, minY, minZ, maxX + 1, maxY + 1, maxZ + 1);
        }
    }
}
