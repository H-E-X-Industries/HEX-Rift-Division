package com.trd.block.basic.industrial.radio;

import com.mojang.serialization.MapCodec;
import com.trd.block.entity.ModBlockEntities;
import com.trd.block.entity.industrial.radio.PortableRadioBlockEntity;
import com.trd.sound.ModSounds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Industrial Portable Radio tabletop block (4 horizontal facings, battery-powered 3D audio stream player).
 */
public class PortableRadioBlock extends BaseEntityBlock {

    public static final MapCodec<PortableRadioBlock> CODEC = simpleCodec(PortableRadioBlock::new);
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;

    // Pre-computed zero-allocation VoxelShapes matching portable_radio.obj bounds (X: 1.76..14.24, Y: 0..11.0, Z: 4.26..11.36)
    private static final VoxelShape SHAPE_NORTH = Block.box(1.75, 0.0, 4.25, 14.25, 11.0, 11.4);
    private static final VoxelShape SHAPE_SOUTH = Block.box(1.75, 0.0, 4.6, 14.25, 11.0, 11.75);
    private static final VoxelShape SHAPE_EAST  = Block.box(4.6, 0.0, 1.75, 11.75, 11.0, 14.25);
    private static final VoxelShape SHAPE_WEST  = Block.box(4.25, 0.0, 1.75, 11.4, 11.0, 14.25);

    // Generous non-overlapping local NORTH-facing (-Z front) sub-hitboxes in [0..1] block space.
    // Facing NORTH (-Z): viewer-LEFT = higher X (+X), viewer-RIGHT = lower X (-X).
    // Vertical split at Y = 0.256 guarantees zero overlap between knobs (below) and PLAY/STOP buttons (above).
    private static final double VOL_MIN_X = 0.318, VOL_MAX_X = 0.478;
    private static final double TUNE_MIN_X = 0.180, TUNE_MAX_X = 0.318;
    private static final double KNOB_MIN_Y = 0.096, KNOB_MAX_Y = 0.256;

    // Green PLAY button (viewer-left, above Volume knob): geometry X=[0.3635,0.4475], Y=[0.2705,0.3196]
    // Red STOP button (viewer-right, above Tuner knob):   geometry X=[0.2690,0.3530], Y=[0.2705,0.3196]
    private static final double PLAY_MIN_X = 0.358, PLAY_MAX_X = 0.468;
    private static final double STOP_MIN_X = 0.248, STOP_MAX_X = 0.358;
    private static final double BTN_MIN_Y = 0.256, BTN_MAX_Y = 0.342;

    private static final double FRONT_MIN_Z = 0.220, FRONT_MAX_Z = 0.355;

    private static final int HIT_NONE = 0;
    private static final int HIT_VOLUME_KNOB = 1;
    private static final int HIT_TUNE_KNOB = 2;
    private static final int HIT_PLAY_BUTTON = 3;
    private static final int HIT_STOP_BUTTON = 4;

    public PortableRadioBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected @NotNull MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return this.defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override
    public @NotNull BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    public @NotNull BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(FACING)));
    }

    @Override
    public @NotNull RenderShape getRenderShape(@NotNull BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    public @NotNull VoxelShape getShape(BlockState state, @NotNull BlockGetter level, @NotNull BlockPos pos, @NotNull CollisionContext context) {
        return switch (state.getValue(FACING)) {
            case SOUTH -> SHAPE_SOUTH;
            case EAST -> SHAPE_EAST;
            case WEST -> SHAPE_WEST;
            default -> SHAPE_NORTH;
        };
    }

    @Override
    protected @NotNull InteractionResult useWithoutItem(
            @NotNull BlockState state, Level level, @NotNull BlockPos pos,
            @NotNull Player player, @NotNull BlockHitResult hitResult
    ) {
        int controlHit = detectFrontControlHit(state.getValue(FACING), pos, hitResult.getLocation());
        if (controlHit != HIT_NONE) {
            if (!level.isClientSide && level.getBlockEntity(pos) instanceof PortableRadioBlockEntity radio) {
                switch (controlHit) {
                    case HIT_VOLUME_KNOB -> {
                        float delta = player.isShiftKeyDown() ? -0.10f : 0.10f;
                        float newVol = radio.adjustVolumeFromKnob(delta);
                        int pct = Math.round(newVol * 100.0f);
                        float pitch = 0.90f + newVol * 0.22f;
                        level.playSound(null, pos, ModSounds.PORTABLE_RADIO_KNOB_CLICK.get(), SoundSource.BLOCKS, 0.72f, pitch);
                        player.displayClientMessage(Component.translatable("message.trd.portable_radio.volume", pct), true);
                    }
                    case HIT_TUNE_KNOB -> {
                        int step = player.isShiftKeyDown() ? -1 : 1;
                        String selectedUrl = radio.cycleRecentStationFromKnob(step);
                        if (selectedUrl == null) {
                            level.playSound(null, pos, ModSounds.PORTABLE_RADIO_KNOB_CLICK.get(), SoundSource.BLOCKS, 0.45f, 0.72f);
                            player.displayClientMessage(Component.translatable("message.trd.portable_radio.no_recent"), true);
                        } else {
                            int idx = radio.getActiveRecentIndex() + 1;
                            int total = radio.getRecentUrls().size();
                            String shortName = PortableRadioBlockEntity.formatShortStationName(selectedUrl);
                            float pitch = 1.04f + level.random.nextFloat() * 0.08f;
                            level.playSound(null, pos, ModSounds.PORTABLE_RADIO_KNOB_CLICK.get(), SoundSource.BLOCKS, 0.74f, pitch);
                            player.displayClientMessage(
                                    Component.translatable("message.trd.portable_radio.station", idx, total, shortName),
                                    true
                            );
                        }
                    }
                    case HIT_PLAY_BUTTON -> {
                        PortableRadioBlockEntity.InWorldPlayResult result = radio.handleInWorldPlayClick();
                        switch (result) {
                            case STARTED -> {
                                String shortName = PortableRadioBlockEntity.formatShortStationName(radio.getStreamUrl());
                                level.playSound(null, pos, ModSounds.PORTABLE_RADIO_BUTTON_PLAY.get(), SoundSource.BLOCKS, 0.75f, 1.0f);
                                player.displayClientMessage(
                                        Component.translatable("message.trd.portable_radio.playing", shortName),
                                        true
                                );
                            }
                            case NO_URL -> {
                                level.playSound(null, pos, ModSounds.PORTABLE_RADIO_BUTTON_PLAY.get(), SoundSource.BLOCKS, 0.45f, 0.74f);
                                player.displayClientMessage(Component.translatable("message.trd.portable_radio.no_url"), true);
                            }
                            case NO_POWER -> {
                                level.playSound(null, pos, ModSounds.PORTABLE_RADIO_BUTTON_PLAY.get(), SoundSource.BLOCKS, 0.45f, 0.68f);
                                player.displayClientMessage(Component.translatable("message.trd.portable_radio.no_power"), true);
                            }
                        }
                    }
                    case HIT_STOP_BUTTON -> {
                        radio.handleStopAction();
                        level.playSound(null, pos, ModSounds.PORTABLE_RADIO_BUTTON_STOP.get(), SoundSource.BLOCKS, 0.75f, 1.0f);
                        player.displayClientMessage(Component.translatable("message.trd.portable_radio.stopped"), true);
                    }
                }
            }
            return InteractionResult.sidedSuccess(level.isClientSide);
        }

        if (!level.isClientSide && player instanceof ServerPlayer serverPlayer) {
            if (level.getBlockEntity(pos) instanceof PortableRadioBlockEntity radio) {
                radio.syncToPlayer(serverPlayer);
                serverPlayer.openMenu(radio, pos);
            }
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    /**
     * Transforms world hit position back into unrotated NORTH-facing [0..1] block space and tests front controls.
     */
    private static int detectFrontControlHit(Direction facing, BlockPos pos, Vec3 hitWorld) {
        double wx = hitWorld.x - pos.getX();
        double wy = hitWorld.y - pos.getY();
        double wz = hitWorld.z - pos.getZ();

        double lx;
        double lz;
        switch (facing) {
            case EAST -> {
                lx = wz;
                lz = 1.0 - wx;
            }
            case SOUTH -> {
                lx = 1.0 - wx;
                lz = 1.0 - wz;
            }
            case WEST -> {
                lx = 1.0 - wz;
                lz = wx;
            }
            default -> {
                lx = wx;
                lz = wz;
            }
        }

        if (lz < FRONT_MIN_Z || lz > FRONT_MAX_Z) {
            return HIT_NONE;
        }
        if (wy >= KNOB_MIN_Y && wy <= KNOB_MAX_Y) {
            if (lx >= VOL_MIN_X && lx <= VOL_MAX_X) {
                return HIT_VOLUME_KNOB;
            }
            if (lx >= TUNE_MIN_X && lx < TUNE_MAX_X) {
                return HIT_TUNE_KNOB;
            }
        } else if (wy > BTN_MIN_Y && wy <= BTN_MAX_Y) {
            if (lx >= PLAY_MIN_X && lx <= PLAY_MAX_X) {
                return HIT_PLAY_BUTTON;
            }
            if (lx >= STOP_MIN_X && lx < STOP_MAX_X) {
                return HIT_STOP_BUTTON;
            }
        }
        return HIT_NONE;
    }

    @Override
    public void onRemove(BlockState state, @NotNull Level level, @NotNull BlockPos pos, BlockState newState, boolean movedByPiston) {
        if (!state.is(newState.getBlock())) {
            if (!level.isClientSide && level.getBlockEntity(pos) instanceof PortableRadioBlockEntity radio) {
                ItemStack battery = radio.getBatteryHandler().getStackInSlot(0);
                if (!battery.isEmpty()) {
                    Containers.dropItemStack(level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, battery);
                }
            }
        }
        super.onRemove(state, level, pos, newState, movedByPiston);
    }

    @Override
    public @Nullable BlockEntity newBlockEntity(@NotNull BlockPos pos, @NotNull BlockState state) {
        return new PortableRadioBlockEntity(pos, state);
    }

    @Override
    public @Nullable <T extends BlockEntity> BlockEntityTicker<T> getTicker(
            Level level, @NotNull BlockState state, @NotNull BlockEntityType<T> type
    ) {
        if (level.isClientSide) return null;
        return createTickerHelper(type, ModBlockEntities.PORTABLE_RADIO_BE.get(), PortableRadioBlockEntity::serverTick);
    }
}
