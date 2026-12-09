package com.trd.block.basic.industrial.lighting;

import com.mojang.serialization.MapCodec;
import com.trd.api.industiral.energy.EnergyNetworkManager;
import com.trd.block.basic.industrial.energy.WireBlock;
import com.trd.block.entity.industrial.lighting.FloodlightBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.Map;

/**
 * Industrial swiveling searchlight fixture (Floodlight).
 * Supports 6-sided mounting to solid surfaces and {@link WireBlock} cable runs (floor, ceiling, and walls).
 * Power cables connect strictly to the stationary mounting base face.
 * Features real-time player aim tracking (Yaw + Pitch), spherical raycast occlusion, and long-range illumination.
 */
public class FloodlightBlock extends BaseEntityBlock implements SimpleWaterloggedBlock {
    public static final MapCodec<FloodlightBlock> CODEC = simpleCodec(FloodlightBlock::new);
    public static final DirectionProperty MOUNT_FACE = BlockStateProperties.FACING;
    public static final DirectionProperty FACING = MOUNT_FACE;
    public static final BooleanProperty LIT = BlockStateProperties.LIT;
    public static final BooleanProperty WATERLOGGED = BlockStateProperties.WATERLOGGED;

    // Bounding boxes for all 6 MOUNT_FACE orientations matching Floodlight 2.0 OBJ (13.5x14.5x13.5 pixels)
    private static final Map<Direction, VoxelShape> SHAPES = Map.of(
            Direction.UP,    Block.box(1.25, 0.0, 1.25, 14.75, 14.5, 14.75),
            Direction.DOWN,  Block.box(1.25, 1.5, 1.25, 14.75, 16.0, 14.75),
            Direction.NORTH, Block.box(1.25, 1.25, 1.5, 14.75, 14.75, 16.0),
            Direction.SOUTH, Block.box(1.25, 1.25, 0.0, 14.75, 14.75, 14.5),
            Direction.WEST,  Block.box(1.5, 1.25, 1.25, 16.0, 14.75, 14.75),
            Direction.EAST,  Block.box(0.0, 1.25, 1.25, 14.5, 14.75, 14.75)
    );

    public FloodlightBlock(Properties properties) {
        super(properties.noOcclusion().lightLevel(state -> 0));
        this.registerDefaultState(this.stateDefinition.any()
                .setValue(MOUNT_FACE, Direction.UP)
                .setValue(LIT, false)
                .setValue(WATERLOGGED, false));
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(MOUNT_FACE, LIT, WATERLOGGED);
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPES.getOrDefault(state.getValue(MOUNT_FACE), SHAPES.get(Direction.UP));
    }

    @Nullable
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Direction clickedFace = context.getClickedFace();
        boolean inWater = context.getLevel().getFluidState(context.getClickedPos()).getType() == Fluids.WATER;
        BlockState state = this.defaultBlockState()
                .setValue(MOUNT_FACE, clickedFace)
                .setValue(LIT, false)
                .setValue(WATERLOGGED, inWater);
        if (state.canSurvive(context.getLevel(), context.getClickedPos())) {
            return state;
        }
        return null;
    }

    @Override
    public FluidState getFluidState(BlockState state) {
        return state.getValue(WATERLOGGED) ? Fluids.WATER.getSource(false) : super.getFluidState(state);
    }

    @Override
    public boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
        Direction mountFace = state.getValue(MOUNT_FACE);
        BlockPos supportPos = pos.relative(mountFace.getOpposite());
        BlockState support = level.getBlockState(supportPos);
        // Allow attachment to wires (string-light effect) or solid block faces
        if (support.getBlock() instanceof WireBlock) {
            return true;
        }
        return support.isFaceSturdy(level, supportPos, mountFace);
    }

    @Override
    public BlockState updateShape(BlockState state, Direction direction, BlockState neighborState,
                                  LevelAccessor level, BlockPos currentPos, BlockPos neighborPos) {
        if (state.getValue(WATERLOGGED)) {
            level.scheduleTick(currentPos, Fluids.WATER, Fluids.WATER.getTickDelay(level));
        }
        if (direction == state.getValue(MOUNT_FACE).getOpposite() && !state.canSurvive(level, currentPos)) {
            return state.getValue(WATERLOGGED) ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState();
        }
        return super.updateShape(state, direction, neighborState, level, currentPos, neighborPos);
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new FloodlightBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> blockEntityType) {
        return (lvl, pos, st, be) -> {
            if (be instanceof FloodlightBlockEntity floodlightBE) {
                if (lvl.isClientSide) {
                    floodlightBE.clientTick(lvl, pos, st);
                } else {
                    floodlightBE.serverTick((ServerLevel) lvl, pos, st);
                }
            }
        };
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean isMoving) {
        super.onPlace(state, level, pos, oldState, isMoving);
        if (!state.is(oldState.getBlock()) && !level.isClientSide()) {
            Direction connectionSide = state.getValue(MOUNT_FACE).getOpposite();
            BlockPos wirePos = pos.relative(connectionSide);
            level.neighborChanged(wirePos, state.getBlock(), pos);
            level.updateNeighborsAt(pos, state.getBlock());
            if (level instanceof ServerLevel serverLevel) {
                EnergyNetworkManager.get(serverLevel).addNode(pos);
            }
        }
    }

    @Override
    protected void neighborChanged(BlockState state, Level level, BlockPos pos, Block block, BlockPos fromPos, boolean isMoving) {
        super.neighborChanged(state, level, pos, block, fromPos, isMoving);
        if (!level.isClientSide()) {
            if (!state.canSurvive(level, pos)) {
                dropResources(state, level, pos, level.getBlockEntity(pos));
                BlockState restored = state.getValue(WATERLOGGED)
                        ? Blocks.WATER.defaultBlockState()
                        : Blocks.AIR.defaultBlockState();
                level.setBlock(pos, restored, Block.UPDATE_ALL);
                return;
            }
            if (level.getBlockEntity(pos) instanceof FloodlightBlockEntity floodlightBE) {
                floodlightBE.markRaycastDirty();
            }
        }
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
                                              Player player, InteractionHand hand, BlockHitResult hitResult) {
        if (stack.getItem() instanceof BucketItem) {
            return ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION;
        }
        return handleAimInteraction(state, level, pos, player);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
                                               Player player, BlockHitResult hitResult) {
        ItemInteractionResult res = handleAimInteraction(state, level, pos, player);
        return res.result();
    }

    /**
     * Interactively updates floodlight target orientation along the player's world-space look vector
     * across ALL 6 mount faces (floor, ceiling, and all 4 walls) via the exact inverse mount basis
     * {@code Q_mount.conjugate()}. Sneak-interacting resets to neutral world pitch 0°.
     */
    private ItemInteractionResult handleAimInteraction(BlockState state, Level level, BlockPos pos, Player player) {
        if (level.getBlockEntity(pos) instanceof FloodlightBlockEntity floodlightBE) {
            Direction mount = state.getValue(MOUNT_FACE);
            if (player.isShiftKeyDown()) {
                float displayWorldYaw;
                double resetDx, resetDy, resetDz;
                if (mount.getAxis().isHorizontal()) {
                    // Wall-mounted neutral reset: point straight out perpendicular to the wall (world pitch 0°)
                    displayWorldYaw = mount.toYRot();
                    resetDx = mount.getStepX();
                    resetDy = 0.0;
                    resetDz = mount.getStepZ();
                } else {
                    // Floor / Ceiling neutral reset: horizontal along player's facing direction (world pitch 0°)
                    Direction horiz = player.getDirection();
                    displayWorldYaw = horiz.toYRot();
                    resetDx = horiz.getStepX();
                    resetDy = 0.0;
                    resetDz = horiz.getStepZ();
                }
                floodlightBE.setTargetWorldDirection(mount, resetDx, resetDy, resetDz, 0.0f);
                level.playSound(null, pos, SoundEvents.IRON_TRAPDOOR_OPEN, SoundSource.BLOCKS, 0.25f, 1.6f);
                if (!level.isClientSide) {
                    player.displayClientMessage(
                            Component.translatable("message.trd.floodlight.reset", Math.round(displayWorldYaw)),
                            true
                    );
                }
            } else {
                Vec3 look = player.getLookAngle();
                floodlightBE.setTargetWorldDirection(mount, look.x, look.y, look.z, floodlightBE.targetYaw);
                level.playSound(null, pos, SoundEvents.IRON_TRAPDOOR_OPEN, SoundSource.BLOCKS, 0.25f, 1.6f);
                if (!level.isClientSide) {
                    Vector3f achieved = floodlightBE.getTargetWorldDirection(mount);
                    float horizSq = achieved.x * achieved.x + achieved.z * achieved.z;
                    float dispYaw = horizSq > 1.0e-6f
                            ? Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-achieved.x, achieved.z)))
                            : Mth.wrapDegrees(player.getYRot());
                    float dispPitch = (float) Math.toDegrees(Math.asin(Mth.clamp(achieved.y, -1.0f, 1.0f)));
                    player.displayClientMessage(
                            Component.translatable("message.trd.floodlight.aim", Math.round(dispYaw), Math.round(dispPitch)),
                            true
                    );
                }
            }
            return ItemInteractionResult.sidedSuccess(level.isClientSide());
        }
        return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
    }

    @Override
    public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
        if (!level.isClientSide()) {
            if (level.getBlockEntity(pos) instanceof FloodlightBlockEntity floodlightBE) {
                floodlightBE.cleanupLightBlocks();
            }
        }
        return super.playerWillDestroy(level, pos, state, player);
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean isMoving) {
        if (!state.is(newState.getBlock())) {
            if (!level.isClientSide()) {
                if (level instanceof ServerLevel serverLevel) {
                    EnergyNetworkManager.get(serverLevel).removeNode(pos);
                }
                if (level.getBlockEntity(pos) instanceof FloodlightBlockEntity floodlightBE) {
                    floodlightBE.cleanupLightBlocks();
                }
            }
            super.onRemove(state, level, pos, newState, isMoving);
            level.updateNeighborsAt(pos, state.getBlock());
        }
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }
}
