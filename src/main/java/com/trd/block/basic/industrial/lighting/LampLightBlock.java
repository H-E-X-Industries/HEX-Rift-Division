package com.trd.block.basic.industrial.lighting;

import com.trd.block.basic.ModBlocks;
import com.trd.block.entity.industrial.lighting.LinearFixtureBlockEntity;
import com.trd.block.entity.industrial.lighting.SocketBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Lightweight, invisible, non-colliding, replaceable air-light helper block placed by lit
 * {@link ElectricLampBlock} fixtures to extend room illumination beyond vanilla torch range.
 *
 * Self-verifies via scheduled and random ticks using a ref-counted parent map (plus a fast
 * loaded-chunk BlockEntity fallback after world reloads) so orphan "ghost lights" cannot persist.
 */
public class LampLightBlock extends Block implements SimpleWaterloggedBlock {
    public static final IntegerProperty LEVEL = IntegerProperty.create("level", 1, 15);
    public static final BooleanProperty WATERLOGGED = BlockStateProperties.WATERLOGGED;
    public static final int MAX_VERIFY_RADIUS = 14;

    // Per-dimension reference table: lightPos -> (parentSocketPos -> requestedLightLevel)
    private static final Map<ServerLevel, Map<BlockPos, Map<BlockPos, Integer>>> ACTIVE_OWNERS =
            Collections.synchronizedMap(new WeakHashMap<>());

    public LampLightBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any()
                .setValue(LEVEL, 15)
                .setValue(WATERLOGGED, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(LEVEL, WATERLOGGED);
    }

    @Override
    public FluidState getFluidState(BlockState state) {
        return state.getValue(WATERLOGGED) ? Fluids.WATER.getSource(false) : super.getFluidState(state);
    }

    @Override
    protected BlockState updateShape(BlockState state, Direction direction, BlockState neighborState,
                                     LevelAccessor level, BlockPos currentPos, BlockPos neighborPos) {
        if (state.getValue(WATERLOGGED)) {
            level.scheduleTick(currentPos, Fluids.WATER, Fluids.WATER.getTickDelay(level));
        }
        return super.updateShape(state, direction, neighborState, level, currentPos, neighborPos);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.INVISIBLE;
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return Shapes.empty();
    }

    @Override
    public VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return Shapes.empty();
    }

    @Override
    public VoxelShape getVisualShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return Shapes.empty();
    }

    @Override
    public boolean propagatesSkylightDown(BlockState state, BlockGetter level, BlockPos pos) {
        return true;
    }

    @Override
    protected int getLightBlock(BlockState state, BlockGetter level, BlockPos pos) {
        return 0;
    }

    @Override
    protected boolean useShapeForLightOcclusion(BlockState state) {
        return false;
    }

    @Override
    public float getShadeBrightness(BlockState state, BlockGetter level, BlockPos pos) {
        return 1.0f;
    }

    @Override
    public boolean canBeReplaced(BlockState state, BlockPlaceContext useContext) {
        return true;
    }

    @Override
    public boolean canBeReplaced(BlockState state, Fluid fluid) {
        // Waterlogged nodes preserve their water source intact; dry air nodes yield cleanly to flowing fluids
        return !state.getValue(WATERLOGGED);
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean isMoving) {
        super.onPlace(state, level, pos, oldState, isMoving);
        // Strictly event-driven lifecycle: do NOT schedule recurring ticks on every helper air light block.
    }

    @Override
    protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        verifyOrRemove(level, pos, state);
    }

    @Override
    protected void randomTick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        verifyOrRemove(level, pos, state);
    }

    // ==================== OWNER MANAGEMENT & ONE-SHOT ORPHAN SAFETY ====================

    private static Map<BlockPos, Map<BlockPos, Integer>> getLevelMap(ServerLevel level) {
        synchronized (ACTIVE_OWNERS) {
            return ACTIVE_OWNERS.computeIfAbsent(level, k -> new HashMap<>());
        }
    }

    /**
     * One-shot safety check scheduled ONLY when an unowned light block encounters unloaded neighbor
     * chunks during orphan verification (never scheduled on healthy owned light blocks).
     */
    private static void scheduleOneShotOrphanCheck(ServerLevel level, BlockPos pos) {
        if (!level.getBlockTicks().hasScheduledTick(pos, ModBlocks.LAMP_LIGHT.get())) {
            level.scheduleTick(pos, ModBlocks.LAMP_LIGHT.get(), 80 + level.random.nextInt(40));
        }
    }

    /**
     * Checks whether a position is strictly safe for placing a helper light node:
     * ONLY empty AIR, CAVE_AIR, or an existing LampLightBlock (never solids, fluids, or player builds).
     */
    public static boolean isSafeAirSlot(BlockState state) {
        return state.is(Blocks.AIR) || state.is(Blocks.CAVE_AIR) || state.is(ModBlocks.LAMP_LIGHT.get());
    }

    /**
     * Claims a helper light node on behalf of a lit fixture and places/updates the block ONLY when
     * the existing block is not already a LampLightBlock with the exact target (or higher) light level.
     */
    public static boolean claimLightNode(ServerLevel level, BlockPos lightPos, BlockPos socketPos, int requestedLevel) {
        if (!level.isLoaded(lightPos)) {
            return false;
        }

        BlockState existing = level.getBlockState(lightPos);
        if (!isSafeAirSlot(existing)) {
            return false;
        }

        int clampedLevel = Math.max(1, Math.min(15, requestedLevel));
        int bestLevel = clampedLevel;

        Map<BlockPos, Map<BlockPos, Integer>> levelMap = getLevelMap(level);
        synchronized (levelMap) {
            Map<BlockPos, Integer> owners = levelMap.get(lightPos);
            if (owners == null) {
                owners = new HashMap<>(2);
                levelMap.put(lightPos.immutable(), owners);
                owners.put(socketPos.immutable(), clampedLevel);
            } else {
                Integer prev = owners.get(socketPos);
                if (prev == null || prev != clampedLevel) {
                    owners.put(socketPos.immutable(), clampedLevel);
                }
                for (int lvl : owners.values()) {
                    if (lvl > bestLevel) {
                        bestLevel = lvl;
                    }
                }
            }
        }

        // Short-circuit redundant setBlock on overlapping ovals so light engine & chunk mesher stay idle
        if (existing.is(ModBlocks.LAMP_LIGHT.get())) {
            int existingLevel = existing.getValue(LEVEL);
            boolean expectedWater = existing.getFluidState().getType() == Fluids.WATER;
            if (existingLevel == bestLevel && existing.getValue(WATERLOGGED) == expectedWater) {
                return true;
            }
            level.setBlock(
                    lightPos,
                    existing.setValue(LEVEL, bestLevel).setValue(WATERLOGGED, expectedWater),
                    Block.UPDATE_ALL
            );
            return true;
        }

        boolean waterlogged = existing.getFluidState().getType() == Fluids.WATER;
        BlockState desired = ModBlocks.LAMP_LIGHT.get().defaultBlockState()
                .setValue(LEVEL, bestLevel)
                .setValue(WATERLOGGED, waterlogged);
        level.setBlock(lightPos, desired, Block.UPDATE_ALL);
        return true;
    }

    /**
     * Re-registers ownership in memory (used on chunk/world load without forcing extra block updates).
     */
    public static void registerOwnerInMemory(ServerLevel level, BlockPos lightPos, BlockPos socketPos, int requestedLevel) {
        int clampedLevel = Math.max(1, Math.min(15, requestedLevel));
        Map<BlockPos, Map<BlockPos, Integer>> levelMap = getLevelMap(level);
        synchronized (levelMap) {
            levelMap.computeIfAbsent(lightPos.immutable(), k -> new HashMap<>())
                    .put(socketPos.immutable(), clampedLevel);
        }
    }

    /**
     * Releases a socket's claim on a helper light node and immediately removes the block if no
     * other active lit lamp still illuminates that position.
     */
    public static void releaseLightNode(ServerLevel level, BlockPos lightPos, BlockPos socketPos, boolean removeBlockIfUnused) {
        int remainingBestLevel = 0;

        Map<BlockPos, Map<BlockPos, Integer>> levelMap = getLevelMap(level);
        synchronized (levelMap) {
            Map<BlockPos, Integer> owners = levelMap.get(lightPos);
            if (owners != null) {
                owners.remove(socketPos);
                if (owners.isEmpty()) {
                    levelMap.remove(lightPos);
                } else {
                    for (int lvl : owners.values()) {
                        if (lvl > remainingBestLevel) {
                            remainingBestLevel = lvl;
                        }
                    }
                }
            }
        }

        if (!removeBlockIfUnused || !level.isLoaded(lightPos)) {
            return;
        }

        BlockState current = level.getBlockState(lightPos);
        if (!current.is(ModBlocks.LAMP_LIGHT.get())) {
            return;
        }

        if (remainingBestLevel <= 0) {
            BlockState restored = current.getValue(WATERLOGGED)
                    ? Blocks.WATER.defaultBlockState()
                    : Blocks.AIR.defaultBlockState();
            level.setBlock(lightPos, restored, Block.UPDATE_ALL);
        } else if (current.getValue(LEVEL) != remainingBestLevel) {
            level.setBlock(lightPos, current.setValue(LEVEL, remainingBestLevel), Block.UPDATE_ALL);
        }
    }

    /**
     * Verifies that at least one live, lit, unbroken parent lamp owns this helper light block;
     * otherwise removes it cleanly to prevent orphan ghost lights.
     */
    private static void verifyOrRemove(ServerLevel level, BlockPos lightPos, BlockState state) {
        if (!state.is(ModBlocks.LAMP_LIGHT.get())) {
            return;
        }

        int validBestLevel = 0;
        boolean hasUnloadedOwner = false;

        Map<BlockPos, Map<BlockPos, Integer>> levelMap = getLevelMap(level);
        synchronized (levelMap) {
            Map<BlockPos, Integer> owners = levelMap.get(lightPos);
            if (owners != null) {
                Iterator<Map.Entry<BlockPos, Integer>> it = owners.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<BlockPos, Integer> entry = it.next();
                    BlockPos parentPos = entry.getKey();
                    if (!level.isLoaded(parentPos)) {
                        hasUnloadedOwner = true;
                        validBestLevel = Math.max(validBestLevel, entry.getValue());
                        continue;
                    }
                    if (isActiveLitParent(level, parentPos, lightPos)) {
                        validBestLevel = Math.max(validBestLevel, entry.getValue());
                    } else {
                        it.remove();
                    }
                }
                if (owners.isEmpty()) {
                    levelMap.remove(lightPos);
                }
            }
        }

        // Fast loaded-chunk BlockEntity fallback if in-memory map had no entries (e.g. after world reload)
        if (validBestLevel == 0 && !hasUnloadedOwner) {
            int minChunkX = SectionPos.blockToSectionCoord(lightPos.getX() - MAX_VERIFY_RADIUS);
            int maxChunkX = SectionPos.blockToSectionCoord(lightPos.getX() + MAX_VERIFY_RADIUS);
            int minChunkZ = SectionPos.blockToSectionCoord(lightPos.getZ() - MAX_VERIFY_RADIUS);
            int maxChunkZ = SectionPos.blockToSectionCoord(lightPos.getZ() + MAX_VERIFY_RADIUS);

            boolean allNeighborChunksLoaded = true;
            for (int cx = minChunkX; cx <= maxChunkX; cx++) {
                for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                    LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                    if (chunk == null) {
                        allNeighborChunksLoaded = false;
                        continue;
                    }
                    for (BlockEntity be : chunk.getBlockEntities().values()) {
                        if (be instanceof SocketBlockEntity socketBE) {
                            BlockPos parentPos = socketBE.getBlockPos();
                            if (Math.abs(parentPos.getX() - lightPos.getX()) <= MAX_VERIFY_RADIUS
                                    && Math.abs(parentPos.getY() - lightPos.getY()) <= MAX_VERIFY_RADIUS
                                    && Math.abs(parentPos.getZ() - lightPos.getZ()) <= MAX_VERIFY_RADIUS
                                    && isActiveLitParent(level, parentPos, lightPos)) {
                                int lvl = ((ElectricLampBlock) level.getBlockState(parentPos).getBlock()).getExtendedLightLevel();
                                registerOwnerInMemory(level, lightPos, parentPos, lvl);
                                validBestLevel = Math.max(validBestLevel, lvl);
                            }
                        } else if (be instanceof LinearFixtureBlockEntity linearBE && linearBE.isMain()) {
                            BlockPos parentPos = linearBE.getBlockPos();
                            if (Math.abs(parentPos.getX() - lightPos.getX()) <= MAX_VERIFY_RADIUS
                                    && Math.abs(parentPos.getY() - lightPos.getY()) <= MAX_VERIFY_RADIUS
                                    && Math.abs(parentPos.getZ() - lightPos.getZ()) <= MAX_VERIFY_RADIUS
                                    && isActiveLitParent(level, parentPos, lightPos)) {
                                int lvl = linearBE.getExtendedLightLevel();
                                registerOwnerInMemory(level, lightPos, parentPos, lvl);
                                validBestLevel = Math.max(validBestLevel, lvl);
                            }
                        }
                    }
                }
            }

            if (validBestLevel == 0 && !allNeighborChunksLoaded) {
                // Neighbor chunk still loading; one-shot safety retry instead of removing prematurely
                scheduleOneShotOrphanCheck(level, lightPos);
                return;
            }
        }

        if (validBestLevel <= 0 && !hasUnloadedOwner) {
            BlockState restored = state.getValue(WATERLOGGED)
                    ? Blocks.WATER.defaultBlockState()
                    : Blocks.AIR.defaultBlockState();
            level.setBlock(lightPos, restored, Block.UPDATE_ALL);
            return;
        }

        if (validBestLevel > 0 && state.getValue(LEVEL) != validBestLevel) {
            level.setBlock(lightPos, state.setValue(LEVEL, validBestLevel), Block.UPDATE_ALL);
        }
        // Healthy owned light block: never re-schedule recurring per-block verification ticks!
    }

    private static boolean isActiveLitParent(ServerLevel level, BlockPos parentPos, BlockPos lightPos) {
        BlockState parentState = level.getBlockState(parentPos);
        if (parentState.getBlock() instanceof ElectricLampBlock) {
            if (!parentState.getValue(ElectricLampBlock.LIT) || parentState.getValue(ElectricLampBlock.BROKEN)) {
                return false;
            }
            BlockEntity be = level.getBlockEntity(parentPos);
            return be instanceof SocketBlockEntity socketBE && socketBE.ownsLightNode(lightPos);
        }
        if (parentState.getBlock() instanceof LinearFixtureBlock) {
            if (!parentState.getValue(LinearFixtureBlock.LIT)
                    || parentState.getValue(LinearFixtureBlock.PART) != LinearFixtureBlock.FixturePart.MAIN) {
                return false;
            }
            BlockEntity be = level.getBlockEntity(parentPos);
            return be instanceof LinearFixtureBlockEntity linearBE && linearBE.ownsLightNode(lightPos);
        }
        return false;
    }
}
