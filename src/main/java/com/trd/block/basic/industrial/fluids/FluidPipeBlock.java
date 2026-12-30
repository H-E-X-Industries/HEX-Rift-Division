package com.trd.block.basic.industrial.fluids;

import com.trd.api.industiral.fluids.system.*;
import com.trd.block.entity.industrial.fluids.FluidPipeBlockEntity;
import com.trd.item.industrial.fluids.FluidIdentifierItem;
import com.trd.item.industrial.tools.ScrewdriverItem;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;


public class FluidPipeBlock extends Block implements EntityBlock, SimpleWaterloggedBlock {

    public static final BooleanProperty NORTH = BlockStateProperties.NORTH;
    public static final BooleanProperty SOUTH = BlockStateProperties.SOUTH;
    public static final BooleanProperty EAST = BlockStateProperties.EAST;
    public static final BooleanProperty WEST = BlockStateProperties.WEST;
    public static final BooleanProperty UP = BlockStateProperties.UP;
    public static final BooleanProperty DOWN = BlockStateProperties.DOWN;
    public static final BooleanProperty NONE = BooleanProperty.create("none");
    public static final BooleanProperty WATERLOGGED = BlockStateProperties.WATERLOGGED;

    public static final java.util.Map<Direction, BooleanProperty> PROPERTY_BY_DIRECTION = java.util.Map.of(
            Direction.NORTH, NORTH,
            Direction.SOUTH, SOUTH,
            Direction.EAST, EAST,
            Direction.WEST, WEST,
            Direction.UP, UP,
            Direction.DOWN, DOWN
    );

    private final PipeTier tier;

    private static final VoxelShape CORE = Block.box(5.0D, 5.0D, 5.0D, 11.0D, 11.0D, 11.0D);
    private static final VoxelShape UP_SHAPE = Block.box(5.0D, 11.0D, 5.0D, 11.0D, 16.0D, 11.0D);
    private static final VoxelShape DOWN_SHAPE = Block.box(5.0D, 0.0D, 5.0D, 11.0D, 5.0D, 11.0D);
    private static final VoxelShape NORTH_SHAPE = Block.box(5.0D, 5.0D, 0.0D, 11.0D, 11.0D, 5.0D);
    private static final VoxelShape SOUTH_SHAPE = Block.box(5.0D, 5.0D, 11.0D, 11.0D, 11.0D, 16.0D);
    private static final VoxelShape WEST_SHAPE = Block.box(0.0D, 5.0D, 5.0D, 5.0D, 11.0D, 11.0D);
    private static final VoxelShape EAST_SHAPE = Block.box(11.0D, 5.0D, 5.0D, 16.0D, 11.0D, 11.0D);

    public FluidPipeBlock(PipeTier tier, Properties properties) {
        super(properties);
        this.tier = tier;
        this.registerDefaultState(this.stateDefinition.any()
                .setValue(NORTH, false).setValue(SOUTH, false)
                .setValue(EAST, false).setValue(WEST, false)
                .setValue(UP, false).setValue(DOWN, false)
                .setValue(NONE, true)
                .setValue(WATERLOGGED, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(NORTH, SOUTH, EAST, WEST, UP, DOWN, NONE, WATERLOGGED);
    }

    public static final com.mojang.serialization.MapCodec<FluidPipeBlock> CODEC = simpleCodec(properties -> new FluidPipeBlock(com.trd.api.industiral.fluids.system.PipeTier.BRONZE, properties));
    @Override protected com.mojang.serialization.MapCodec<? extends Block> codec() { return CODEC; }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        VoxelShape shape = CORE;
        if (state.getValue(NONE)) {
            return Shapes.or(shape, NORTH_SHAPE, SOUTH_SHAPE, EAST_SHAPE, WEST_SHAPE, UP_SHAPE, DOWN_SHAPE);
        }
        boolean n = state.getValue(NORTH), s = state.getValue(SOUTH), e = state.getValue(EAST),
                w = state.getValue(WEST), u = state.getValue(UP), d = state.getValue(DOWN);
        if (n) shape = Shapes.or(shape, NORTH_SHAPE);
        if (s) shape = Shapes.or(shape, SOUTH_SHAPE);
        if (e) shape = Shapes.or(shape, EAST_SHAPE);
        if (w) shape = Shapes.or(shape, WEST_SHAPE);
        if (u) shape = Shapes.or(shape, UP_SHAPE);
        if (d) shape = Shapes.or(shape, DOWN_SHAPE);

        if (n && !s && !(e || w || u || d)) shape = Shapes.or(shape, SOUTH_SHAPE);
        if (s && !n && !(e || w || u || d)) shape = Shapes.or(shape, NORTH_SHAPE);
        if (e && !w && !(n || s || u || d)) shape = Shapes.or(shape, WEST_SHAPE);
        if (w && !e && !(n || s || u || d)) shape = Shapes.or(shape, EAST_SHAPE);
        if (u && !d && !(n || s || e || w)) shape = Shapes.or(shape, DOWN_SHAPE);
        if (d && !u && !(n || s || e || w)) shape = Shapes.or(shape, UP_SHAPE);
        return shape;
    }

    @org.jetbrains.annotations.Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new FluidPipeBlockEntity(pos, state);
    }

    @Override
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean isMoving) {
        if (!level.isClientSide && !oldState.is(this)) {
            FluidNetworkManager.get((ServerLevel) level).addNode(pos);
            level.scheduleTick(pos, this, 2);
        }
        super.onPlace(state, level, pos, oldState, isMoving);
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean isMoving) {
        if (!level.isClientSide && !state.is(newState.getBlock())) {
            FluidNetworkManager.get((ServerLevel) level).removeNode(pos);
        }
        super.onRemove(state, level, pos, newState, isMoving);
    }

    public PipeTier getTier() { return this.tier; }

    @Override
    public void appendHoverText(net.minecraft.world.item.ItemStack stack, net.minecraft.world.item.Item.TooltipContext context, java.util.List<net.minecraft.network.chat.Component> tooltip, net.minecraft.world.item.TooltipFlag flag) {
        super.appendHoverText(stack, context, tooltip, flag);

        tooltip.add(Component.translatable("tooltip.trd.fluid_pipe.max_temp").withStyle(ChatFormatting.GRAY)
                .append(Component.literal(tier.getMaxTemperature() + " °C").withStyle(ChatFormatting.GOLD)));

        tooltip.add(Component.translatable("tooltip.trd.fluid_pipe.max_corrosion").withStyle(ChatFormatting.GRAY)
                .append(Component.literal(String.valueOf(tier.getMaxCorrosivity())).withStyle(ChatFormatting.YELLOW)));
    }

    @Override
    protected net.minecraft.world.ItemInteractionResult useItemOn(net.minecraft.world.item.ItemStack stack, BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
        if (stack.getItem() instanceof ScrewdriverItem && ScrewdriverItem.getLinkedPos(stack) == null) {
            if (!level.isClientSide && level instanceof ServerLevel serverLevel) {
                handleScrewdriverUse(serverLevel, pos, state, player, hit);
            }
            return net.minecraft.world.ItemInteractionResult.sidedSuccess(level.isClientSide);
        }

        if (stack.getItem() instanceof FluidIdentifierItem) {
            if (!level.isClientSide) {
                ServerLevel serverLevel = (ServerLevel) level;
                String selectedFluidId = FluidIdentifierItem.getSelectedFluid(stack);
                Fluid fluidToSet = Fluids.EMPTY;
                if (!selectedFluidId.equals("none")) {
                    fluidToSet = net.minecraft.core.registries.BuiltInRegistries.FLUID.get(net.minecraft.resources.ResourceLocation.parse(selectedFluidId));
                    if (fluidToSet == null) fluidToSet = Fluids.EMPTY;
                }

            if (player.isCrouching()) {
                BlockEntity startBe = level.getBlockEntity(pos);
                if (!(startBe instanceof FluidPipeBlockEntity startPipe)) return net.minecraft.world.ItemInteractionResult.sidedSuccess(level.isClientSide);
                Fluid originalFilter = startPipe.getFilterFluid();

                java.util.Set<BlockPos> positionsToUpdate = new java.util.HashSet<>();
                java.util.Queue<BlockPos> queue = new java.util.LinkedList<>();
                
                queue.add(pos);
                positionsToUpdate.add(pos);
                
                while (!queue.isEmpty()) {
                    BlockPos currentPos = queue.poll();
                    BlockEntity currentBe = serverLevel.getBlockEntity(currentPos);
                    if (!(currentBe instanceof FluidPipeBlockEntity currentPipe)) continue;
                    for (Direction dir : Direction.values()) {
                        if (currentPipe.isSideBlocked(dir)) continue;
                        BlockPos neighborPos = currentPos.relative(dir);
                        if (!positionsToUpdate.contains(neighborPos) && serverLevel.isLoaded(neighborPos)) {
                            BlockEntity neighborBE = serverLevel.getBlockEntity(neighborPos);
                            if (neighborBE instanceof FluidPipeBlockEntity neighborPipe) {
                                if (!neighborPipe.isSideBlocked(dir.getOpposite())
                                        && neighborPipe.getFilterFluid() == originalFilter) {
                                    queue.add(neighborPos);
                                    positionsToUpdate.add(neighborPos);
                                }
                            }
                        }
                    }
                }

                FluidNetworkManager manager = FluidNetworkManager.get(serverLevel);
                for (BlockPos nodePos : positionsToUpdate) {
                    com.trd.api.industiral.fluids.system.FluidNetwork net = manager.getNetwork(nodePos);
                    if (net != null) {
                        net.invalidateFluidCache();
                    }
                }
                for (BlockPos nodePos : positionsToUpdate) manager.removeNode(nodePos);

                int updateCount = 0;
                for (BlockPos nodePos : positionsToUpdate) {
                    if (serverLevel.isLoaded(nodePos)) {
                        BlockEntity nodeBe = serverLevel.getBlockEntity(nodePos);
                        if (nodeBe instanceof FluidPipeBlockEntity pipeBE) {
                            pipeBE.setFilterFluid(fluidToSet); 
                            updateCount++;
                        }
                        manager.addNode(nodePos);
                        BlockState curState = serverLevel.getBlockState(nodePos);
                        BlockState nextState = this.updateConnections(serverLevel, nodePos, curState);
                        if (!nextState.equals(curState)) {
                            serverLevel.setBlock(nodePos, nextState, 3);
                        }
                        nextState.updateNeighbourShapes(serverLevel, nodePos, 3);
                    }
                }
                
                boolean isResetting = selectedFluidId.equals("none");
                level.playSound(null, pos, isResetting ? SoundEvents.ENDERMAN_TELEPORT : SoundEvents.PLAYER_LEVELUP, SoundSource.BLOCKS, 1.0F, isResetting ? 0.8F : 1.2F);
                String fluidName = isResetting ? "EMPTY" : Component.translatable(fluidToSet.getFluidType().getDescriptionId()).getString();
                player.displayClientMessage(Component.literal("§a" + (isResetting ? "Pipe line filter reset." : "Pipe line filter set: " + fluidName) + " §7(" + updateCount + " pipes)"), true);
            } else {
                if (level.getBlockEntity(pos) instanceof FluidPipeBlockEntity be) {
                    FluidNetworkManager manager = FluidNetworkManager.get(serverLevel);
                    com.trd.api.industiral.fluids.system.FluidNetwork net = manager.getNetwork(pos);
                    if (net != null) {
                        net.invalidateFluidCache();
                    }
                    manager.removeNode(pos);
                    be.setFilterFluid(fluidToSet);
                    manager.addNode(pos);
                    level.setBlock(pos, this.updateConnections(level, pos, state), 3);
                    if (selectedFluidId.equals("none")) {
                        player.displayClientMessage(Component.literal("§eFilter reset (Pipe accepts all)"), true);
                        level.playSound(null, pos, SoundEvents.ENDERMAN_TELEPORT, SoundSource.BLOCKS, 1.0F, 0.8F);
                    } else {
                        String fluidName = Component.translatable(fluidToSet.getFluidType().getDescriptionId()).getString();
                        player.displayClientMessage(Component.literal("§aFilter: §f" + fluidName), true);
                        level.playSound(null, pos, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.BLOCKS, 1.0F, 1.2F);
                    }
                }
            }
            }
            return net.minecraft.world.ItemInteractionResult.sidedSuccess(level.isClientSide);
        }
        return net.minecraft.world.ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
    }

    private BlockState updateConnections(LevelAccessor level, BlockPos pos, BlockState state) {
        boolean n = canConnectTo(level, pos, pos.north(), Direction.NORTH);
        boolean s = canConnectTo(level, pos, pos.south(), Direction.SOUTH);
        boolean e = canConnectTo(level, pos, pos.east(), Direction.EAST);
        boolean w = canConnectTo(level, pos, pos.west(), Direction.WEST);
        boolean u = canConnectTo(level, pos, pos.above(), Direction.UP);
        boolean d = canConnectTo(level, pos, pos.below(), Direction.DOWN);
        boolean none = !(n || s || e || w || u || d);
        return state.setValue(NORTH, n).setValue(SOUTH, s).setValue(EAST, e).setValue(WEST, w).setValue(UP, u).setValue(DOWN, d).setValue(NONE, none);
    }

    @Override
    public void tick(BlockState state, ServerLevel level, BlockPos pos, net.minecraft.util.RandomSource random) {
        if (checkExternalMeltdown(level, pos)) return;
    }

    private boolean checkExternalMeltdown(ServerLevel level, BlockPos pos) {
        com.trd.api.industiral.fluids.system.PipeTier tier = this.getTier();
        java.util.List<BlockPos> positionsToCheck = new java.util.ArrayList<>();
        positionsToCheck.add(pos);
        for (Direction dir : Direction.values()) positionsToCheck.add(pos.relative(dir));

        for (BlockPos checkPos : positionsToCheck) {
            net.minecraft.world.level.material.FluidState fluidState = level.getFluidState(checkPos);
            if (!fluidState.isEmpty()) {
                Fluid fluid = fluidState.getType();
                int tempC = getFluidTemperatureCelsius(fluid);
                int corr = 0;
                if (fluid.getFluidType() instanceof BaseFluidType base) corr = base.getCorrosivity();
                else if (fluid == Fluids.LAVA || fluid == Fluids.FLOWING_LAVA) tempC = 1000;

                if (tempC > tier.getMaxTemperature() || corr > tier.getMaxCorrosivity()) {
                    level.destroyBlock(pos, false);
                    level.playSound(null, pos, SoundEvents.LAVA_EXTINGUISH, net.minecraft.sounds.SoundSource.BLOCKS, 1.0F, 1.0F);
                    return true;
                }
            }
        }
        return false;
    }

    private static int getFluidTemperatureCelsius(Fluid fluid) {
        if (fluid == Fluids.WATER || fluid == Fluids.FLOWING_WATER) return 20;
        if (fluid == Fluids.LAVA || fluid == Fluids.FLOWING_LAVA) return 1000;
        if (fluid.getFluidType() instanceof BaseFluidType base) return base.getDisplayTemperature();
        return fluid.getFluidType().getTemperature() - 273;
    }

    @Override
    public FluidState getFluidState(BlockState state) {
        return state.getValue(WATERLOGGED) ? Fluids.WATER.getSource(false) : super.getFluidState(state);
    }

    @Override
    public BlockState updateShape(BlockState state, Direction dir, BlockState neighborState, LevelAccessor level, BlockPos currentPos, BlockPos neighborPos) {
        if (state.getValue(WATERLOGGED)) level.scheduleTick(currentPos, Fluids.WATER, Fluids.WATER.getTickDelay(level));
        if (!level.isClientSide()) level.scheduleTick(currentPos, this, 2);
        return updateConnections(level, currentPos, state);
    }

    private void handleScrewdriverUse(ServerLevel level, BlockPos pos, BlockState state, Player player, BlockHitResult hit) {
        if (!(level.getBlockEntity(pos) instanceof FluidPipeBlockEntity myBE)) return;

        FluidNetworkManager manager = FluidNetworkManager.get(level);

        // Shift+ПКМ отвёрткой: сброс всех заблокированных сторон на этой трубе (и ответных у соседних труб)
        if (player.isCrouching()) {
            if (!myBE.hasBlockedSides()) {
                player.displayClientMessage(Component.translatable("message.trd.fluid_pipe.no_blocked_sides"), true);
                return;
            }
            java.util.List<BlockPos> affectedPipes = new java.util.ArrayList<>();
            affectedPipes.add(pos);
            for (Direction dir : Direction.values()) {
                if (myBE.isSideBlocked(dir)) {
                    BlockPos neighborPos = pos.relative(dir);
                    if (level.getBlockState(neighborPos).getBlock() instanceof FluidPipeBlock
                            && level.getBlockEntity(neighborPos) instanceof FluidPipeBlockEntity neighborBE
                            && neighborBE.isSideBlocked(dir.getOpposite())) {
                        affectedPipes.add(neighborPos);
                    }
                }
            }

            for (BlockPos p : affectedPipes) {
                FluidNetwork net = manager.getNetwork(p);
                if (net != null) net.invalidateFluidCache();
                manager.removeNode(p);
            }

            for (Direction dir : Direction.values()) {
                if (myBE.isSideBlocked(dir)) {
                    BlockPos neighborPos = pos.relative(dir);
                    if (level.getBlockState(neighborPos).getBlock() instanceof FluidPipeBlock
                            && level.getBlockEntity(neighborPos) instanceof FluidPipeBlockEntity neighborBE) {
                        neighborBE.setSideBlocked(dir.getOpposite(), false);
                    }
                }
            }
            myBE.clearBlockedSides();

            for (BlockPos p : affectedPipes) {
                manager.addNode(p);
                refreshPipeBlockState(level, p);
            }
            level.updateNeighborsAt(pos, this);
            level.playSound(null, pos, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.BLOCKS, 0.9F, 1.3F);
            player.displayClientMessage(Component.translatable("message.trd.fluid_pipe.sides_reset"), true);
            return;
        }

        // Обычный ПКМ отвёрткой: размыкание / замыкание выбранной стороны
        Direction targetSide = resolveClickedSide(pos, hit);
        BlockPos neighborPos = pos.relative(targetSide);
        BlockState neighborState = level.getBlockState(neighborPos);
        boolean neighborIsPipe = neighborState.getBlock() instanceof FluidPipeBlock;
        FluidPipeBlockEntity neighborBE = (neighborIsPipe && level.getBlockEntity(neighborPos) instanceof FluidPipeBlockEntity nbe)
                ? nbe : null;

        boolean currentlyBlocked = myBE.isSideBlocked(targetSide)
                || (neighborBE != null && neighborBE.isSideBlocked(targetSide.getOpposite()));
        boolean nextBlocked = !currentlyBlocked;

        FluidNetwork net1 = manager.getNetwork(pos);
        if (net1 != null) net1.invalidateFluidCache();
        manager.removeNode(pos);

        if (neighborBE != null) {
            FluidNetwork net2 = manager.getNetwork(neighborPos);
            if (net2 != null) net2.invalidateFluidCache();
            manager.removeNode(neighborPos);
        }

        myBE.setSideBlocked(targetSide, nextBlocked);
        if (neighborBE != null) {
            neighborBE.setSideBlocked(targetSide.getOpposite(), nextBlocked);
        }

        manager.addNode(pos);
        if (neighborBE != null) {
            manager.addNode(neighborPos);
        }

        refreshPipeBlockState(level, pos);
        if (neighborBE != null) {
            refreshPipeBlockState(level, neighborPos);
        }
        level.updateNeighborsAt(pos, this);

        level.playSound(null, pos, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.BLOCKS, 0.9F, nextBlocked ? 0.85F : 1.25F);
        Component sideName = Component.translatable("direction.trd." + targetSide.getName());
        player.displayClientMessage(Component.translatable(
                nextBlocked ? "message.trd.fluid_pipe.side_disconnected" : "message.trd.fluid_pipe.side_connected",
                sideName
        ), true);
    }

    private static void refreshPipeBlockState(ServerLevel level, BlockPos pos) {
        BlockState cur = level.getBlockState(pos);
        if (cur.getBlock() instanceof FluidPipeBlock pipeBlock) {
            BlockState updated = pipeBlock.updateConnections(level, pos, cur);
            if (!updated.equals(cur)) {
                level.setBlock(pos, updated, 3);
            }
            updated.updateNeighbourShapes(level, pos, 3);
        }
    }

    /**
     * Определяет, какую сторону трубы имел в виду игрок:
     * - если клик пришёлся на конкретный рукав трубы -> направление этого рукава;
     * - если клик по центральному ядру или камуфляжной трубе (полный куб) -> грань клика.
     */
    private Direction resolveClickedSide(BlockPos pos, BlockHitResult hit) {
        if (this instanceof PaintablePipeBlock) {
            return hit.getDirection();
        }
        double lx = hit.getLocation().x - pos.getX();
        double ly = hit.getLocation().y - pos.getY();
        double lz = hit.getLocation().z - pos.getZ();
        final double min = 5.0 / 16.0;
        final double max = 11.0 / 16.0;
        final double eps = 1e-4;

        if (lx < min - eps) return Direction.WEST;
        if (lx > max + eps) return Direction.EAST;
        if (ly < min - eps) return Direction.DOWN;
        if (ly > max + eps) return Direction.UP;
        if (lz < min - eps) return Direction.NORTH;
        if (lz > max + eps) return Direction.SOUTH;
        return hit.getDirection();
    }

    private boolean canConnectTo(LevelAccessor level, BlockPos myPos, BlockPos neighborPos, Direction dir) {
        if (level.getBlockEntity(myPos) instanceof FluidPipeBlockEntity myBE && myBE.isSideBlocked(dir)) {
            return false;
        }
        BlockState neighborState = level.getBlockState(neighborPos);
        if (neighborState.getBlock() instanceof FluidPipeBlock) {
            if (level.getBlockEntity(neighborPos) instanceof FluidPipeBlockEntity neighborBE) {
                if (neighborBE.isSideBlocked(dir.getOpposite())) {
                    return false;
                }
                Fluid myFilter = (level.getBlockEntity(myPos) instanceof FluidPipeBlockEntity myBE)
                        ? myBE.getFilterFluid()
                        : Fluids.EMPTY;
                return myFilter == neighborBE.getFilterFluid();
            }
        }
        BlockEntity neighborBE = level.getBlockEntity(neighborPos);
        if (neighborBE != null && level instanceof Level realLevel) {
            return realLevel.getCapability(net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.BLOCK, neighborPos, neighborState, neighborBE, dir.getOpposite()) != null;
        }
        return false;
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        FluidState fluidstate = context.getLevel().getFluidState(context.getClickedPos());
        BlockState baseState = this.defaultBlockState().setValue(WATERLOGGED, fluidstate.getType() == Fluids.WATER);
        return updateConnections(context.getLevel(), context.getClickedPos(), baseState);
    }

    @Override
    public void animateTick(BlockState state, Level level, BlockPos pos, net.minecraft.util.RandomSource random) {
        if (!state.getValue(WATERLOGGED)) return;
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof FluidPipeBlockEntity pipeBE && pipeBE.hasFlowed()) {
            Fluid fluid = pipeBE.getFilterFluid();
            if (fluid != Fluids.EMPTY && getFluidTemperatureCelsius(fluid) > 100) {
                if (random.nextInt(3) == 0) {
                    double d0 = pos.getX() + 0.5D + (random.nextDouble() - 0.5D) * 0.5D;
                    double d1 = pos.getY() + 0.6D + (random.nextDouble() * 0.4D);
                    double d2 = pos.getZ() + 0.5D + (random.nextDouble() - 0.5D) * 0.5D;
                    level.addParticle(net.minecraft.core.particles.ParticleTypes.BUBBLE_COLUMN_UP, d0, d1, d2, 0.0D, 0.05D, 0.0D);
                }
            }
        }
    }
}
