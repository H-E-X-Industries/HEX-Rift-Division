package com.trd.block.basic.industrial.energy;


import com.trd.item.industrial.energy.EnergyCellItem;
import com.trd.item.tools.ScrewdriverItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import com.trd.api.energy.EnergyNetworkManager;
import com.trd.block.entity.ModBlockEntities;
import com.trd.block.entity.industrial.energy.MachineBatteryBlockEntity;

import javax.annotation.Nullable;

/**
 * Универсальный класс блока каркаса энергохранилища.
 * Каркас сам по себе имеет 0 ёмкости. Параметры определяются энергоячейками.
 *
 * На лицевой стороне блока расположены 4 слота (2x2) для энергоячеек.
 * ПКМ с ячейкой в руке -> вставка.
 * ПКМ с отвёрткой -> извлечение.
 * Пустая рука ПКМ -> открытие GUI.
 */
public class MachineBatteryBlock extends BaseEntityBlock {
    public static final com.mojang.serialization.MapCodec<MachineBatteryBlock> CODEC = simpleCodec(MachineBatteryBlock::new);
    @Override
    protected com.mojang.serialization.MapCodec<? extends BaseEntityBlock> codec() { return CODEC; }
    public static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;

    public MachineBatteryBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return getCustomShape(state);
    }

    @Override
    public VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return getCustomShape(state);
    }

    @Override
    public VoxelShape getOcclusionShape(BlockState state, BlockGetter level, BlockPos pos) {
        // Для occlusion culling — чуть меньше полного блока, чтобы не было артефактов
        return getCustomShape(state);
    }

    /**
     * Создаёт хитбокс с углублением 1.5 пикселя (0.09375) на фронтовой стороне.
     * 1 пиксель = 1/16 = 0.0625
     */
    private VoxelShape getCustomShape(BlockState state) {
        Direction facing = state.getValue(FACING);

        // 1.5 пикселя = 0.09375
        double inset = 1.5 / 16.0;

        double minX = 0, minY = 0, minZ = 0;
        double maxX = 1, maxY = 1, maxZ = 1;

        // Углубление с ТЫЛЬНОЙ стороны (противоположной facing)
        switch (facing) {
            case NORTH -> minZ += inset; // Тыл на юге (Z+), увеличиваем minZ
            case SOUTH -> maxZ -= inset; // Тыл на севере (Z-), уменьшаем maxZ
            case WEST -> minX += inset;  // Тыл на востоке (X+), увеличиваем minX
            case EAST -> maxX -= inset;  // Тыл на западе (X-), уменьшаем maxX
        }

        return Shapes.box(minX, minY, minZ, maxX, maxY, maxZ);
    }


    @Override
    public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        return this.defaultBlockState().setValue(FACING, ctx.getHorizontalDirection().getOpposite());
    }

    @Override
    public BlockState rotate(BlockState state, Rotation rot) {
        return state.setValue(FACING, rot.rotate(state.getValue(FACING)));
    }

    @Override
    public BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(FACING)));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }


    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new MachineBatteryBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        return createTickerHelper(type, ModBlockEntities.MACHINE_BATTERY_BE.get(), MachineBatteryBlockEntity::tick);
    }

    @Override
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean isMoving) {
        super.onPlace(state, level, pos, oldState, isMoving);
        if (!state.is(oldState.getBlock()) && !level.isClientSide()) {
            level.invalidateCapabilities(pos);
            if (level instanceof ServerLevel serverLevel) {
                EnergyNetworkManager.get(serverLevel).refreshNode(pos);
            }
            level.updateNeighborsAt(pos, state.getBlock());
        }
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean isMoving) {
        boolean blockChanged = !state.is(newState.getBlock());
        if (blockChanged && !level.isClientSide()) {
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof MachineBatteryBlockEntity battery) {
                // Extract cells through extractCell so each absorbs energy from the frame before removal
                for (int i = 0; i < MachineBatteryBlockEntity.CELL_SLOT_COUNT; i++) {
                    if (!battery.isCellEmpty(i)) {
                        ItemStack cell = battery.extractCell(i);
                        if (!cell.isEmpty()) {
                            popResource(level, pos, cell);
                        }
                    }
                }

                // Drop all items from battery charging/discharging slots
                net.neoforged.neoforge.items.IItemHandler handler = level.getCapability(net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.BLOCK, pos, state, battery, null);
                if (handler != null) {
                    for (int slot = 0; slot < handler.getSlots(); slot++) {
                        ItemStack stack = handler.getStackInSlot(slot);
                        if (!stack.isEmpty()) {
                            popResource(level, pos, stack.copy());
                        }
                    }
                }
            }
        }
        // Remove BlockEntity FIRST so setRemoved() marks it removed before network recalculation & neighbor updates
        super.onRemove(state, level, pos, newState, isMoving);
        if (blockChanged && !level.isClientSide()) {
            level.invalidateCapabilities(pos);
            if (level instanceof ServerLevel serverLevel) {
                EnergyNetworkManager.get(serverLevel).removeNode(pos);
            }
            level.updateNeighborsAt(pos, state.getBlock());
        }
    }

    @Override
    protected net.minecraft.world.ItemInteractionResult useItemOn(ItemStack heldItem, BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
        InteractionResult res = doUse(state, level, pos, player, hand, hit);
        if (res == InteractionResult.SUCCESS) return net.minecraft.world.ItemInteractionResult.SUCCESS;
        if (res == InteractionResult.CONSUME) return net.minecraft.world.ItemInteractionResult.CONSUME;
        if (res == InteractionResult.PASS) return net.minecraft.world.ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        return net.minecraft.world.ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        return doUse(state, level, pos, player, net.minecraft.world.InteractionHand.MAIN_HAND, hit);
    }

    public InteractionResult doUse(BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
        if (level.isClientSide) return InteractionResult.SUCCESS;

        BlockEntity entity = level.getBlockEntity(pos);
        if (!(entity instanceof MachineBatteryBlockEntity battery)) return InteractionResult.PASS;

        ItemStack heldItem = player.getItemInHand(hand);
        Direction facing = state.getValue(FACING);
        Direction hitFace = hit.getDirection();

        // Взаимодействие с ячейками только с лицевой стороны
        if (hitFace == facing) {
            int cellSlot = getCellSlotFromHit(hit, pos, facing);

            if (cellSlot >= 0) {
                // --- ОТВЁРТКА: извлечение ячейки ---
                if (heldItem.getItem() instanceof ScrewdriverItem) {
                    if (!battery.isCellEmpty(cellSlot)) {
                        ItemStack extracted = battery.extractCell(cellSlot);
                        if (!extracted.isEmpty()) {
                            if (!player.getInventory().add(extracted)) {
                                popResource(level, pos.relative(facing), extracted);
                            }
                            level.playSound(null, pos, SoundEvents.IRON_TRAPDOOR_OPEN, SoundSource.BLOCKS, 0.6f, 1.2f);
                            player.displayClientMessage(Component.translatable("gui.trd.machine_battery.cell_extracted", cellSlot + 1), true);
                            return InteractionResult.CONSUME;
                        }
                    }
                }
                if (heldItem.getItem() instanceof EnergyCellItem) {
                    if (battery.isCellEmpty(cellSlot)) {
                        // [ФИКС] Передаём копию, чтобы insertCell не трогал оригинал в руке
                        ItemStack insertStack = heldItem.copy();
                        if (battery.insertCell(cellSlot, insertStack)) {
                            level.playSound(null, pos, SoundEvents.IRON_TRAPDOOR_CLOSE, SoundSource.BLOCKS, 0.6f, 0.9f);
                            player.displayClientMessage(Component.translatable("gui.trd.machine_battery.cell_inserted", cellSlot + 1), true);

                            // Тратим только в выживании
                            if (!player.isCreative()) {
                                heldItem.shrink(1);
                            }

                            return InteractionResult.CONSUME;
                        }
                    } else {
                        player.displayClientMessage(Component.translatable("gui.trd.machine_battery.slot_occupied", cellSlot + 1), true);
                        return InteractionResult.CONSUME;
                    }
                }
            }
        }

        // --- ПУСТАЯ РУКА или другие предметы: открываем GUI ---
        if (heldItem.isEmpty() || !(heldItem.getItem() instanceof EnergyCellItem)) {
            player.openMenu(battery, pos);
            return InteractionResult.CONSUME;
        }

        return InteractionResult.CONSUME;
    }

    /**
     * Определяет номер слота ячейки (0-3) по координатам клика на лицевой стороне.
     *
     * Лицевая сторона блока разделена на сетку 2x2:
     *   [0] [1]     (верхний левый, верхний правый)
     *   [2] [3]     (нижний левый, нижний правый)
     *
     * Координаты рассчитываются относительно направления facing.
     * Возвращает -1 если клик вне зоны слотов.
     */
    private int getCellSlotFromHit(BlockHitResult hit, BlockPos pos, Direction facing) {
        Vec3 hitVec = hit.getLocation();

        // Локальные координаты внутри блока (0.0 - 1.0)
        double localX = hitVec.x - pos.getX();
        double localY = hitVec.y - pos.getY();
        double localZ = hitVec.z - pos.getZ();

        // Определяем горизонтальную (u) и вертикальную (v) координату на лицевой стороне
        // u = 0 слева, 1 справа (с точки зрения игрока, смотрящего на лицо)
        // v = 0 снизу, 1 сверху
        double u, v;
        v = localY; // Вертикаль всегда по Y

        switch (facing) {
            case NORTH -> u = 1.0 - localX; // Игрок смотрит на юг -> X инвертирован
            case SOUTH -> u = localX;
            case WEST -> u = localZ;
            case EAST -> u = 1.0 - localZ;
            default -> { return -1; }
        }

        // Зона слотов: центральная часть лицевой стороны
        // Отступы: 0.15 по краям (слоты занимают 0.15..0.85 по u и 0.15..0.85 по v)
        double minU = 0.15, maxU = 0.85;
        double minV = 0.15, maxV = 0.85;

        if (u < minU || u > maxU || v < minV || v > maxV) {
            return -1; // Клик вне зоны слотов
        }

        // Нормализуем в пределах зоны слотов (0..1)
        double normU = (u - minU) / (maxU - minU);
        double normV = (v - minV) / (maxV - minV);

        // Определяем колонку (0 = левая, 1 = правая)
        int col = normU < 0.5 ? 0 : 1;

        // Определяем строку (0 = верхняя, 1 = нижняя)
        // v=1 это верх блока, v=0 это низ
        int row = normV >= 0.5 ? 0 : 1;

        // slot = row * 2 + col
        //  [0][1]   верх
        //  [2][3]   низ
        return row * 2 + col;
    }

    @Override
    public void setPlacedBy(Level pLevel, BlockPos pPos, BlockState pState, @Nullable LivingEntity pPlacer, ItemStack pStack) {
        super.setPlacedBy(pLevel, pPos, pState, pPlacer, pStack);

        if (!pLevel.isClientSide) {
            BlockEntity be = pLevel.getBlockEntity(pPos);
            if (be instanceof MachineBatteryBlockEntity batteryBE) {
                net.minecraft.world.item.component.CustomData itemNbt = pStack.getOrDefault(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.EMPTY);
                if (itemNbt != null && itemNbt.contains("BlockEntityTag")) {
                    batteryBE.loadAdditional(itemNbt.copyTag().getCompound("BlockEntityTag"), pLevel.registryAccess());
                    batteryBE.setChanged();
                }
            }
            pLevel.invalidateCapabilities(pPos);
            if (pLevel instanceof ServerLevel serverLevel) {
                EnergyNetworkManager.get(serverLevel).refreshNode(pPos);
            }
            pLevel.updateNeighborsAt(pPos, pState.getBlock());
        }
    }


    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.ENTITYBLOCK_ANIMATED;
    }
}