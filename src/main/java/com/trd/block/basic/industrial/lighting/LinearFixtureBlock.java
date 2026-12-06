package com.trd.block.basic.industrial.lighting;

import com.trd.api.components.LampComponent;
import com.trd.api.capabilities.ModDataComponents;
import com.trd.api.industiral.energy.EnergyNetworkManager;
import com.trd.block.entity.ModBlockEntities;
import com.trd.block.entity.industrial.lighting.LinearFixtureBlockEntity;
import com.trd.item.industrial.lighting.LinearTubeItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 2-block-long industrial T8 linear batten light fixture (Single = 1 tube slot, Double = 2 parallel slots).
 * Supports mounting flush on Ceiling (DOWN), Walls (N/S/E/W horizontal or vertical), and Floor (UP).
 * Uses MAIN + EXTENSION parts so both blocks have accurate oriented VoxelShapes, unified tube interaction,
 * unified destruction/drops, and power forwarding from either half to the Main BlockEntity.
 */
public class LinearFixtureBlock extends Block implements EntityBlock {

    public enum FixturePart implements StringRepresentable {
        MAIN("main"),
        EXTENSION("extension");

        private final String name;

        FixturePart(String name) {
            this.name = name;
        }

        @Override
        public String getSerializedName() {
            return name;
        }
    }

    public static final DirectionProperty MOUNT_FACE = DirectionProperty.create("mount_face");
    public static final DirectionProperty EXTEND_DIR = DirectionProperty.create("extend_dir");
    public static final EnumProperty<FixturePart> PART = EnumProperty.create("part", FixturePart.class);
    public static final BooleanProperty LIT = BlockStateProperties.LIT;

    private final int slotCount;
    // Cached exact oriented VoxelShapes indexed by [mountFace][extendDir][part]
    private final VoxelShape[][][] shapeCache = new VoxelShape[6][6][2];

    public LinearFixtureBlock(Properties properties, int slotCount) {
        super(properties.lightLevel(state -> state.getValue(LIT) ? 15 : 0));
        this.slotCount = slotCount;
        this.registerDefaultState(this.stateDefinition.any()
                .setValue(MOUNT_FACE, Direction.DOWN)
                .setValue(EXTEND_DIR, Direction.NORTH)
                .setValue(PART, FixturePart.MAIN)
                .setValue(LIT, false));
        precomputeShapes();
    }

    public int getSlotCount() {
        return slotCount;
    }

    public boolean isDouble() {
        return slotCount >= 2;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(MOUNT_FACE, EXTEND_DIR, PART, LIT);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        // Static chassis + tubes (unlit, fullbright lit, broken) are chunk-baked via LinearFixtureBakedModel across all 24 orientations
        return RenderShape.MODEL;
    }

    // ==================== 3D ORIENTATION BASIS & EXACT VOXELSHAPES ====================

    /**
     * Computes the lateral "right" unit axis u = extendDir x mountFace (Model +X across fixture width).
     * Together with v = mountFace (Model +Y) and w = -extendDir (Model +Z), [u, v, w] is a
     * right-handed orthonormal rotation matrix (det = +1) for all 24 valid (mountFace, extendDir) pairs.
     */
    public static Vec3 getLateralAxis(Direction mountFace, Direction extendDir) {
        int ex = extendDir.getStepX(), ey = extendDir.getStepY(), ez = extendDir.getStepZ();
        int mx = mountFace.getStepX(), my = mountFace.getStepY(), mz = mountFace.getStepZ();
        return new Vec3(
                ey * mz - ez * my,
                ez * mx - ex * mz,
                ex * my - ey * mx
        );
    }

    /**
     * Transforms a point in default MC block-local space (MOUNT_FACE = UP, EXTEND_DIR = NORTH)
     * around block center (0.5, 0.5, 0.5) into world block-local coordinates for any valid (mountFace, extendDir).
     */
    public static Vec3 transformLocalPoint(double lx, double ly, double lz, Direction mountFace, Direction extendDir) {
        Vec3 u = getLateralAxis(mountFace, extendDir);
        double vx = mountFace.getStepX(), vy = mountFace.getStepY(), vz = mountFace.getStepZ();
        double wx = -extendDir.getStepX(), wy = -extendDir.getStepY(), wz = -extendDir.getStepZ();

        double px = lx - 0.5;
        double py = ly - 0.5;
        double pz = lz - 0.5;

        return new Vec3(
                0.5 + u.x * px + vx * py + wx * pz,
                0.5 + u.y * px + vy * py + wy * pz,
                0.5 + u.z * px + vz * py + wz * pz
        );
    }

    private void precomputeShapes() {
        double halfW = (slotCount == 1) ? 0.125 : 0.235;
        double height = 0.145;

        for (Direction mount : Direction.values()) {
            for (Direction ext : Direction.values()) {
                if (mount.getAxis() == ext.getAxis()) {
                    continue;
                }
                // MAIN half spans Z in [0.0, 0.97] (from shared seam Z=0.0 to rear end-cap Z=0.97)
                shapeCache[mount.ordinal()][ext.ordinal()][FixturePart.MAIN.ordinal()] =
                        makeOrientedBox(0.5 - halfW, 0.0, 0.0, 0.5 + halfW, height, 0.97, mount, ext);
                // EXTENSION half (in its own block coordinates) spans Z in [0.03, 1.0] (front end-cap Z=0.03 to seam Z=1.0)
                shapeCache[mount.ordinal()][ext.ordinal()][FixturePart.EXTENSION.ordinal()] =
                        makeOrientedBox(0.5 - halfW, 0.0, 0.03, 0.5 + halfW, height, 1.0, mount, ext);
            }
        }
    }

    private static VoxelShape makeOrientedBox(double x0, double y0, double z0,
                                              double x1, double y1, double z1,
                                              Direction mount, Direction ext) {
        Vec3 p0 = transformLocalPoint(x0, y0, z0, mount, ext);
        Vec3 p1 = transformLocalPoint(x1, y1, z1, mount, ext);
        return Shapes.box(
                Math.min(p0.x, p1.x), Math.min(p0.y, p1.y), Math.min(p0.z, p1.z),
                Math.max(p0.x, p1.x), Math.max(p0.y, p1.y), Math.max(p0.z, p1.z)
        );
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        Direction mount = state.getValue(MOUNT_FACE);
        Direction ext = state.getValue(EXTEND_DIR);
        FixturePart part = state.getValue(PART);
        VoxelShape cached = shapeCache[mount.ordinal()][ext.ordinal()][part.ordinal()];
        return cached != null ? cached : Block.box(2.0, 13.0, 0.0, 14.0, 16.0, 16.0);
    }

    // ==================== 2-BLOCK PLACEMENT (CEILING / WALL / FLOOR) ====================

    @Nullable
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Level level = context.getLevel();
        BlockPos mainPos = context.getClickedPos();
        Direction mountFace = context.getClickedFace();

        Direction preferredExt = chooseExtendDirection(context, mountFace);
        Direction[] candidates = new Direction[]{preferredExt, preferredExt.getOpposite()};

        for (Direction ext : candidates) {
            if (ext.getAxis() == mountFace.getAxis()) {
                continue;
            }
            BlockPos extPos = mainPos.relative(ext);
            if (level.isInWorldBounds(extPos) && level.getBlockState(extPos).canBeReplaced(context)) {
                return this.defaultBlockState()
                        .setValue(MOUNT_FACE, mountFace)
                        .setValue(EXTEND_DIR, ext)
                        .setValue(PART, FixturePart.MAIN)
                        .setValue(LIT, false);
            }
        }
        return null;
    }

    private static Direction chooseExtendDirection(BlockPlaceContext context, Direction mountFace) {
        if (mountFace.getAxis() == Direction.Axis.Y) {
            // Ceiling or floor: extend along the player's horizontal facing
            return context.getHorizontalDirection();
        }
        // Wall mounting: click-quadrant selection on the clicked block face.
        // Upper/lower quadrant (|dy| >= |dh|) mounts VERTICALLY (UP/DOWN);
        // left/right quadrant (|dh| > |dy|) mounts HORIZONTALLY along the wall.
        Vec3 rel = context.getClickLocation().subtract(Vec3.atCenterOf(context.getClickedPos()));
        Direction cw = mountFace.getClockWise();
        double dy = rel.y;
        double dh = rel.x * cw.getStepX() + rel.z * cw.getStepZ();
        if (Math.abs(dy) >= Math.abs(dh)) {
            return (dy >= 0.0) ? Direction.UP : Direction.DOWN;
        }
        return (dh >= 0.0) ? cw : cw.getOpposite();
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (!level.isClientSide() && state.getValue(PART) == FixturePart.MAIN) {
            Direction extDir = state.getValue(EXTEND_DIR);
            BlockPos extPos = pos.relative(extDir);
            BlockState extState = state.setValue(PART, FixturePart.EXTENSION).setValue(LIT, false);
            level.setBlock(extPos, extState, Block.UPDATE_ALL);
            level.blockUpdated(pos, Blocks.AIR);
            state.updateNeighbourShapes(level, pos, Block.UPDATE_ALL);

            if (level instanceof ServerLevel serverLevel) {
                serverLevel.invalidateCapabilities(pos);
                serverLevel.invalidateCapabilities(extPos);
                EnergyNetworkManager mgr = EnergyNetworkManager.get(serverLevel);
                mgr.refreshNode(pos);
                mgr.refreshNode(extPos);
            }
            notifyPowerNeighbors(level, pos, state);
            notifyPowerNeighbors(level, extPos, extState);
        }
    }

    private static void notifyPowerNeighbors(Level level, BlockPos pos, BlockState state) {
        Direction mountBack = state.getValue(MOUNT_FACE).getOpposite();
        level.neighborChanged(pos.relative(mountBack), state.getBlock(), pos);
        Direction outerEnd = (state.getValue(PART) == FixturePart.MAIN)
                ? state.getValue(EXTEND_DIR).getOpposite()
                : state.getValue(EXTEND_DIR);
        level.neighborChanged(pos.relative(outerEnd), state.getBlock(), pos);
        level.updateNeighborsAt(pos, state.getBlock());
    }

    public static BlockPos getMainPos(BlockPos pos, BlockState state) {
        if (state.getValue(PART) == FixturePart.MAIN) {
            return pos;
        }
        return pos.relative(state.getValue(EXTEND_DIR).getOpposite());
    }

    public static BlockPos getPartnerPos(BlockPos pos, BlockState state) {
        Direction ext = state.getValue(EXTEND_DIR);
        return (state.getValue(PART) == FixturePart.MAIN) ? pos.relative(ext) : pos.relative(ext.getOpposite());
    }

    // ==================== UNIFIED DESTRUCTION & DROPS ====================

    @Override
    protected BlockState updateShape(BlockState state, Direction direction, BlockState neighborState,
                                     LevelAccessor level, BlockPos currentPos, BlockPos neighborPos) {
        Direction toPartner = (state.getValue(PART) == FixturePart.MAIN)
                ? state.getValue(EXTEND_DIR)
                : state.getValue(EXTEND_DIR).getOpposite();

        if (direction == toPartner) {
            FixturePart expectedPartner = (state.getValue(PART) == FixturePart.MAIN)
                    ? FixturePart.EXTENSION
                    : FixturePart.MAIN;
            if (!neighborState.is(this)
                    || neighborState.getValue(PART) != expectedPartner
                    || neighborState.getValue(MOUNT_FACE) != state.getValue(MOUNT_FACE)
                    || neighborState.getValue(EXTEND_DIR) != state.getValue(EXTEND_DIR)) {
                return Blocks.AIR.defaultBlockState();
            }
        }
        return super.updateShape(state, direction, neighborState, level, currentPos, neighborPos);
    }

    @Override
    protected void neighborChanged(BlockState state, Level level, BlockPos pos, Block block, BlockPos fromPos, boolean isMoving) {
        super.neighborChanged(state, level, pos, block, fromPos, isMoving);
        if (!level.isClientSide()) {
            BlockPos mainPos = getMainPos(pos, state);
            if (level.getBlockEntity(mainPos) instanceof LinearFixtureBlockEntity mainBE) {
                mainBE.markLightNodesDirty();
            }
        }
    }

    @Override
    public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
        if (!level.isClientSide()) {
            FixturePart part = state.getValue(PART);
            BlockPos mainPos = getMainPos(pos, state);
            BlockPos partnerPos = getPartnerPos(pos, state);
            BlockState mainState = level.getBlockState(mainPos);

            if (level instanceof ServerLevel sl && level.getBlockEntity(mainPos) instanceof LinearFixtureBlockEntity mainBE) {
                mainBE.cleanupLightNodes(sl);
                // If breaking the EXTENSION block in survival, drop the fixture + tubes from Main cleanly
                if (part == FixturePart.EXTENSION && !player.isCreative()) {
                    List<ItemStack> drops = collectFixtureDrops(mainBE);
                    for (ItemStack drop : drops) {
                        popResource(level, pos, drop);
                    }
                    mainBE.clearAllSlotsWithoutSync();
                } else if (player.isCreative()) {
                    mainBE.clearAllSlotsWithoutSync();
                }
            }

            // Destroy partner half without double-dropping
            BlockState partnerState = level.getBlockState(partnerPos);
            if (partnerState.is(this) && partnerState.getValue(PART) != part) {
                level.setBlock(partnerPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL | Block.UPDATE_SUPPRESS_DROPS);
                level.levelEvent(player, 2001, partnerPos, Block.getId(partnerState));
            }
        }
        return super.playerWillDestroy(level, pos, state, player);
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean isMoving) {
        boolean blockChanged = !state.is(newState.getBlock());
        if (blockChanged && !level.isClientSide() && level instanceof ServerLevel serverLevel) {
            if (state.getValue(PART) == FixturePart.MAIN
                    && level.getBlockEntity(pos) instanceof LinearFixtureBlockEntity mainBE) {
                mainBE.cleanupLightNodes(serverLevel);
            }
        }
        super.onRemove(state, level, pos, newState, isMoving);
        if (blockChanged) {
            if (!level.isClientSide() && level instanceof ServerLevel serverLevel) {
                serverLevel.invalidateCapabilities(pos);
                EnergyNetworkManager.get(serverLevel).removeNode(pos);

                // Ensure partner half is also cleaned up (e.g., explosions / non-player removal).
                // If EXTENSION was broken first by a non-player event while MAIN still exists,
                // destroy MAIN with drops enabled so installed tubes are preserved without duplication.
                BlockPos partnerPos = getPartnerPos(pos, state);
                BlockState partnerState = serverLevel.getBlockState(partnerPos);
                if (partnerState.is(this) && partnerState.getValue(PART) != state.getValue(PART)) {
                    if (partnerState.getValue(PART) == FixturePart.MAIN) {
                        if (serverLevel.getBlockEntity(partnerPos) instanceof LinearFixtureBlockEntity partnerMain) {
                            partnerMain.cleanupLightNodes(serverLevel);
                        }
                        serverLevel.destroyBlock(partnerPos, true);
                    } else {
                        serverLevel.setBlock(partnerPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL | Block.UPDATE_SUPPRESS_DROPS);
                    }
                }
            }
            level.updateNeighborsAt(pos, state.getBlock());
        }
    }

    private List<ItemStack> collectFixtureDrops(LinearFixtureBlockEntity mainBE) {
        List<ItemStack> drops = new ArrayList<>();
        drops.add(new ItemStack(this));
        for (int i = 0; i < slotCount; i++) {
            ItemStack tube = mainBE.createSlotStack(i);
            if (!tube.isEmpty()) {
                drops.add(tube);
            }
        }
        return drops;
    }

    @Override
    @SuppressWarnings("deprecation")
    public List<ItemStack> getDrops(BlockState state, LootParams.Builder builder) {
        if (state.getValue(PART) != FixturePart.MAIN) {
            return Collections.emptyList();
        }
        List<ItemStack> drops = new ArrayList<>();
        drops.add(new ItemStack(this));
        BlockEntity be = builder.getOptionalParameter(LootContextParams.BLOCK_ENTITY);
        if (be instanceof LinearFixtureBlockEntity mainBE) {
            for (int i = 0; i < slotCount; i++) {
                ItemStack tube = mainBE.createSlotStack(i);
                if (!tube.isEmpty()) {
                    drops.add(tube);
                }
            }
        }
        return drops;
    }

    @Override
    protected void randomTick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        super.randomTick(state, level, pos, random);
        // Strictly execute ONLY on MAIN half so 2-block fixtures never double-tick
        if (state.getValue(PART) != FixturePart.MAIN) {
            return;
        }
        if (level.getBlockEntity(pos) instanceof LinearFixtureBlockEntity mainBE) {
            mainBE.applyRandomTickWear(level, pos, state);
        }
    }

    // ==================== UNIFIED PER-SLOT TUBE INSERTION & EXTRACTION ====================

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
                                              Player player, InteractionHand hand, BlockHitResult hitResult) {
        BlockPos mainPos = getMainPos(pos, state);
        if (!(level.getBlockEntity(mainPos) instanceof LinearFixtureBlockEntity mainBE)) {
            return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        }

        int preferredSlot = resolveTargetSlot(pos, state, hitResult);

        // 1. Holding a T8 tube item -> insert into preferred empty slot (or other empty slot on double fixture)
        if (stack.getItem() instanceof LinearTubeItem tubeItem && !player.isShiftKeyDown()) {
            int targetSlot = findEmptySlot(mainBE, preferredSlot);
            if (targetSlot < 0) {
                // If all slots are full and the targeted slot holds a burned-out tube, pop it out cleanly
                if (mainBE.isSlotBroken(preferredSlot) && tryExtractTube(mainBE, preferredSlot, level, pos, player)) {
                    return ItemInteractionResult.sidedSuccess(level.isClientSide());
                }
                return ItemInteractionResult.CONSUME;
            }
            if (!level.isClientSide()) {
                LampComponent comp = stack.getOrDefault(ModDataComponents.LAMP_DATA.get(), LampComponent.DEFAULT);
                mainBE.insertTube(targetSlot, tubeItem.getTubeType(), comp.durability(), comp.isBroken());
                if (!player.isCreative()) {
                    stack.shrink(1);
                }
                level.playSound(null, pos, SoundEvents.LANTERN_PLACE, SoundSource.BLOCKS, 0.7f, 1.35f);
                level.playSound(null, pos, SoundEvents.LEVER_CLICK, SoundSource.BLOCKS, 0.45f, 1.65f);
            }
            return ItemInteractionResult.sidedSuccess(level.isClientSide());
        }

        // 2. Shift + right-click with any item, or right-clicking a broken tube -> extract tube
        if (player.isShiftKeyDown() || mainBE.isSlotBroken(preferredSlot)) {
            if (tryExtractTube(mainBE, preferredSlot, level, pos, player)) {
                return ItemInteractionResult.sidedSuccess(level.isClientSide());
            }
        }

        return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
                                               Player player, BlockHitResult hitResult) {
        BlockPos mainPos = getMainPos(pos, state);
        if (!(level.getBlockEntity(mainPos) instanceof LinearFixtureBlockEntity mainBE)) {
            return InteractionResult.PASS;
        }

        int preferredSlot = resolveTargetSlot(pos, state, hitResult);
        if (tryExtractTube(mainBE, preferredSlot, level, pos, player)) {
            return InteractionResult.sidedSuccess(level.isClientSide());
        }
        return InteractionResult.PASS;
    }

    private int resolveTargetSlot(BlockPos clickedPos, BlockState state, BlockHitResult hitResult) {
        if (slotCount <= 1) {
            return 0;
        }
        Vec3 u = getLateralAxis(state.getValue(MOUNT_FACE), state.getValue(EXTEND_DIR));
        Vec3 rel = hitResult.getLocation().subtract(Vec3.atCenterOf(clickedPos));
        double lateral = rel.dot(u);
        // Slot 0 sits at X = -0.105 (negative lateral), Slot 1 sits at X = +0.105 (positive lateral)
        return (lateral < 0.0) ? 0 : 1;
    }

    private int findEmptySlot(LinearFixtureBlockEntity mainBE, int preferred) {
        if (mainBE.getSlotType(preferred).isEmpty()) {
            return preferred;
        }
        for (int i = 0; i < slotCount; i++) {
            if (mainBE.getSlotType(i).isEmpty()) {
                return i;
            }
        }
        return -1;
    }

    private boolean tryExtractTube(LinearFixtureBlockEntity mainBE, int preferred, Level level, BlockPos pos, Player player) {
        int slotToExtract = -1;
        if (!mainBE.getSlotType(preferred).isEmpty()) {
            slotToExtract = preferred;
        } else {
            for (int i = 0; i < slotCount; i++) {
                if (!mainBE.getSlotType(i).isEmpty()) {
                    slotToExtract = i;
                    break;
                }
            }
        }
        if (slotToExtract < 0) {
            return false;
        }

        if (!level.isClientSide()) {
            boolean wasBroken = mainBE.isSlotBroken(slotToExtract);
            ItemStack tubeStack = mainBE.extractTubeStack(slotToExtract);
            if (!tubeStack.isEmpty() && !player.addItem(tubeStack)) {
                player.drop(tubeStack, false);
            }
            if (wasBroken) {
                level.playSound(null, pos, SoundEvents.GLASS_BREAK, SoundSource.BLOCKS, 0.65f, 1.2f);
            } else {
                level.playSound(null, pos, SoundEvents.LANTERN_HIT, SoundSource.BLOCKS, 0.65f, 1.4f);
                level.playSound(null, pos, SoundEvents.LEVER_CLICK, SoundSource.BLOCKS, 0.45f, 0.95f);
            }
        }
        return true;
    }

    // ==================== BLOCK ENTITY & TICKER ====================

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new LinearFixtureBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide() || state.getValue(PART) != FixturePart.MAIN) {
            return null;
        }
        return type == ModBlockEntities.LINEAR_FIXTURE_BE.get()
                ? (lvl, pos, st, be) -> {
                    if (be instanceof LinearFixtureBlockEntity fixtureBE) {
                        fixtureBE.serverTick((ServerLevel) lvl, pos, st);
                    }
                }
                : null;
    }
}
