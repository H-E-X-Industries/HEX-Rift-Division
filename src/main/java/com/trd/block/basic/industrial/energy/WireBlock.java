package com.trd.block.basic.industrial.energy;

import com.google.common.collect.ImmutableMap;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import org.slf4j.Logger;
import com.trd.api.energy.EnergyNetworkManager;
import com.trd.api.energy.IEnergyConnector;
import com.trd.block.basic.industrial.lighting.ElectricLampBlock;
import com.trd.block.basic.industrial.lighting.EmptySocketBlock;
import com.trd.block.basic.industrial.lighting.FloodlightBlock;
import com.trd.block.basic.industrial.lighting.LinearFixtureBlock;
import com.trd.block.entity.industrial.energy.WireBlockEntity;
import com.trd.capability.ModCapabilities;

import javax.annotation.Nullable;
import java.util.Map;

public class WireBlock extends BaseEntityBlock {
    public static final com.mojang.serialization.MapCodec<WireBlock> CODEC = simpleCodec(WireBlock::new);
    @Override protected com.mojang.serialization.MapCodec<? extends BaseEntityBlock> codec() { return CODEC; }
    private static final Logger LOGGER = LogUtils.getLogger();

    public static final BooleanProperty NORTH = BlockStateProperties.NORTH;
    public static final BooleanProperty EAST = BlockStateProperties.EAST;
    public static final BooleanProperty SOUTH = BlockStateProperties.SOUTH;
    public static final BooleanProperty WEST = BlockStateProperties.WEST;
    public static final BooleanProperty UP = BlockStateProperties.UP;
    public static final BooleanProperty DOWN = BlockStateProperties.DOWN;

    public static final Map<Direction, BooleanProperty> PROPERTIES_MAP = ImmutableMap.of(
            Direction.NORTH, NORTH, Direction.SOUTH, SOUTH,
            Direction.WEST, WEST, Direction.EAST, EAST,
            Direction.UP, UP, Direction.DOWN, DOWN);

    private static final VoxelShape CORE_SHAPE = Block.box(5.5, 5.5, 5.5, 10.5, 10.5, 10.5);
    private static final Map<Direction, VoxelShape> ARM_SHAPES = ImmutableMap.of(
            Direction.NORTH, Block.box(5.5, 5.5, 0, 10.5, 10.5, 5.5),
            Direction.SOUTH, Block.box(5.5, 5.5, 10.5, 10.5, 10.5, 16),
            Direction.WEST, Block.box(0, 5.5, 5.5, 5.5, 10.5, 10.5),
            Direction.EAST, Block.box(10.5, 5.5, 5.5, 16, 10.5, 10.5),
            Direction.UP, Block.box(5.5, 10.5, 5.5, 10.5, 16, 10.5),
            Direction.DOWN, Block.box(5.5, 0, 5.5, 10.5, 5.5, 10.5));

    public WireBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any()
                .setValue(NORTH, false).setValue(EAST, false).setValue(SOUTH, false)
                .setValue(WEST, false).setValue(UP, false).setValue(DOWN, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(NORTH, EAST, SOUTH, WEST, UP, DOWN);
    }

    @Override
    public VoxelShape getShape(BlockState pState, BlockGetter pLevel, BlockPos pPos, CollisionContext pContext) {
        VoxelShape shape = CORE_SHAPE;
        for (Direction dir : Direction.values()) {
            if (pState.getValue(PROPERTIES_MAP.get(dir))) {
                shape = Shapes.or(shape, ARM_SHAPES.get(dir));
            }
        }
        return shape;
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return this.getConnectionState(context.getLevel(), context.getClickedPos());
    }

    @Override
    public BlockState updateShape(BlockState state, Direction facing, BlockState facingState,
            LevelAccessor level, BlockPos pos, BlockPos facingPos) {
        BooleanProperty property = getProperty(facing);
        if (level instanceof Level realLevel) {
            realLevel.invalidateCapabilities(facingPos);
        }
        boolean canConnect = canVisuallyConnectTo(level, facingPos, facing.getOpposite(), facingState);

        if (!level.isClientSide() && level instanceof ServerLevel serverLevel) {
            EnergyNetworkManager manager = EnergyNetworkManager.get(serverLevel);
            if (canConnect) {
                manager.refreshNode(facingPos);
                manager.refreshNode(pos);
            } else if (state.getValue(property)) {
                manager.refreshNode(facingPos);
                manager.refreshNode(pos);
            }
        }

        return state.setValue(property, canConnect);
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean isMoving) {
        super.onPlace(state, level, pos, oldState, isMoving);
        if (!level.isClientSide() && !oldState.is(state.getBlock()) && level instanceof ServerLevel serverLevel) {
            level.invalidateCapabilities(pos);
            BlockState updated = getConnectionState(level, pos);
            if (!updated.equals(state)) {
                level.setBlock(pos, updated, Block.UPDATE_ALL);
            }
            EnergyNetworkManager manager = EnergyNetworkManager.get(serverLevel);
            manager.refreshNode(pos);
            for (Direction dir : Direction.values()) {
                BlockPos neighborPos = pos.relative(dir);
                if (canVisuallyConnectTo(level, neighborPos, dir.getOpposite(), level.getBlockState(neighborPos))) {
                    manager.refreshNode(neighborPos);
                }
            }
        }
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean isMoving) {
        if (!state.is(newState.getBlock())) {
            super.onRemove(state, level, pos, newState, isMoving);
            if (!level.isClientSide() && level instanceof ServerLevel serverLevel) {
                level.invalidateCapabilities(pos);
                EnergyNetworkManager.get(serverLevel).removeNode(pos);
                level.updateNeighborsAt(pos, this);
            }
            return;
        }
        super.onRemove(state, level, pos, newState, isMoving);
    }

    @Override
    protected void neighborChanged(BlockState state, Level level, BlockPos pos, Block neighborBlock, BlockPos fromPos, boolean isMoving) {
        super.neighborChanged(state, level, pos, neighborBlock, fromPos, isMoving);
        if (!level.isClientSide() && level instanceof ServerLevel serverLevel) {
            level.invalidateCapabilities(pos);
            level.invalidateCapabilities(fromPos);

            BlockState updated = getConnectionState(level, pos);
            if (!updated.equals(state)) {
                level.setBlock(pos, updated, Block.UPDATE_ALL);
            }

            EnergyNetworkManager manager = EnergyNetworkManager.get(serverLevel);
            manager.refreshNode(fromPos);
            manager.refreshNode(pos);
        }
    }

    private BlockState getConnectionState(LevelAccessor level, BlockPos pos) {
        return this.defaultBlockState()
                .setValue(DOWN,
                        canVisuallyConnectTo(level, pos.relative(Direction.DOWN), Direction.UP,
                                level.getBlockState(pos.relative(Direction.DOWN))))
                .setValue(UP,
                        canVisuallyConnectTo(level, pos.relative(Direction.UP), Direction.DOWN,
                                level.getBlockState(pos.relative(Direction.UP))))
                .setValue(NORTH,
                        canVisuallyConnectTo(level, pos.relative(Direction.NORTH), Direction.SOUTH,
                                level.getBlockState(pos.relative(Direction.NORTH))))
                .setValue(SOUTH,
                        canVisuallyConnectTo(level, pos.relative(Direction.SOUTH), Direction.NORTH,
                                level.getBlockState(pos.relative(Direction.SOUTH))))
                .setValue(WEST,
                        canVisuallyConnectTo(level, pos.relative(Direction.WEST), Direction.EAST,
                                level.getBlockState(pos.relative(Direction.WEST))))
                .setValue(EAST, canVisuallyConnectTo(level, pos.relative(Direction.EAST), Direction.WEST,
                        level.getBlockState(pos.relative(Direction.EAST))));
    }

    private boolean canVisuallyConnectTo(LevelAccessor world, BlockPos neighborPos, Direction sideFromNeighbor,
            BlockState neighborState) {

        // 1. К другим проводам?
        if (neighborState.getBlock() instanceof WireBlock) {
            return true;
        }

        // 2. [ИСПРАВЛЕНО] Рубильник — всегда цепляемся, но только с боковых сторон
        Block block = neighborState.getBlock();
        if (block instanceof SwitchBlock) {
            Direction facing = neighborState.getValue(SwitchBlock.FACING);

            // Запрещаем верх, низ, лицо и зад рубильника
            if (sideFromNeighbor.getAxis() == Direction.Axis.Y) {
                return false;
            }
            return sideFromNeighbor != facing && sideFromNeighbor != facing.getOpposite();
        }

        // 3. Коннектор — только если провод находится у основания коннектора
        if (block instanceof ConnectorBlock) {
            Direction facing = neighborState.getValue(ConnectorBlock.FACING);
            return sideFromNeighbor == facing.getOpposite();
        }

        // 4. Light fixtures and sockets (string-light effect): wire connects strictly to the base mount face
        if (block instanceof EmptySocketBlock || block instanceof ElectricLampBlock) {
            Direction facing = neighborState.getValue(EmptySocketBlock.FACING);
            return sideFromNeighbor == facing.getOpposite();
        }

        // 5. Floodlight: wire connects strictly to the stationary mounting base face
        if (block instanceof FloodlightBlock) {
            Direction mountFace = neighborState.getValue(FloodlightBlock.MOUNT_FACE);
            return sideFromNeighbor == mountFace.getOpposite();
        }

        // 5.5 Linear T8 tube fixtures: connect to flush mounting backplate or outer end-cap face of either half
        if (block instanceof LinearFixtureBlock) {
            Direction mountFace = neighborState.getValue(LinearFixtureBlock.MOUNT_FACE);
            Direction extDir = neighborState.getValue(LinearFixtureBlock.EXTEND_DIR);
            boolean isMain = neighborState.getValue(LinearFixtureBlock.PART) == LinearFixtureBlock.FixturePart.MAIN;
            Direction outerEnd = isMain ? extDir.getOpposite() : extDir;
            return sideFromNeighbor == mountFace.getOpposite() || sideFromNeighbor == outerEnd;
        }

        // 6. Generic energy receivers and block entities
        BlockEntity be = world.getBlockEntity(neighborPos);
        if (be == null || be.isRemoved()) {
            return false;
        }

        if (be instanceof IEnergyConnector connector && !connector.canConnectEnergy(sideFromNeighbor)) {
            return false;
        }

        if (world instanceof net.minecraft.world.level.Level level) {
            if (level.getCapability(ModCapabilities.ENERGY_CONNECTOR, neighborPos, be.getBlockState(), be, sideFromNeighbor) != null) {
                return true;
            }
            if (level.getCapability(ModCapabilities.ENERGY_PROVIDER, neighborPos, be.getBlockState(), be, sideFromNeighbor) != null) {
                return true;
            }
            if (level.getCapability(ModCapabilities.ENERGY_RECEIVER, neighborPos, be.getBlockState(), be, sideFromNeighbor) != null) {
                return true;
            }
            return level.getCapability(net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage.BLOCK, neighborPos, be.getBlockState(), be, sideFromNeighbor) != null;
        }
        return false;
    }

    public static BooleanProperty getProperty(Direction direction) {
        return switch (direction) {
            case NORTH -> NORTH;
            case EAST -> EAST;
            case SOUTH -> SOUTH;
            case WEST -> WEST;
            case UP -> UP;
            case DOWN -> DOWN;
        };
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new WireBlockEntity(pos, state);
    }
}
