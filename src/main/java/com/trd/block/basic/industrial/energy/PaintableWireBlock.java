package com.trd.block.basic.industrial.energy;

import com.trd.block.entity.industrial.energy.PaintableWireBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import javax.annotation.Nullable;

/**
 * Окрашиваемый провод. Наследует всю логику WireBlock (энергосеть/коннекты).
 * Форма — полный куб; камуфляж и чёрные жерла рисует PaintableConduitRenderer.
 */
public class PaintableWireBlock extends WireBlock {
    public static final com.mojang.serialization.MapCodec<PaintableWireBlock> CODEC = simpleCodec(PaintableWireBlock::new);
    @Override
    protected com.mojang.serialization.MapCodec<? extends BaseEntityBlock> codec() { return CODEC; }

    public PaintableWireBlock(Properties properties) {
        // dynamicShape() disables BlockStateBase's static startup cache so getLightBlock / propagatesSkylightDown /
        // getOcclusionShape dynamically delegate to the live camouflage BlockState in PaintableWireBlockEntity.
        super(properties.dynamicShape());
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new PaintableWireBlockEntity(pos, state);
    }

    @Nullable
    private static BlockState getCamoState(BlockGetter level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof PaintableWireBlockEntity wireBE) {
            BlockState mimic = wireBE.getMimicState();
            if (mimic != null && !mimic.isAir() && !(mimic.getBlock() instanceof PaintableWireBlock)) {
                return mimic;
            }
        }
        return null;
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return Shapes.block();
    }

    @Override
    protected float getShadeBrightness(BlockState state, BlockGetter level, BlockPos pos) {
        return 1.0F;
    }

    @Override
    protected int getLightBlock(BlockState state, BlockGetter level, BlockPos pos) {
        BlockState camo = getCamoState(level, pos);
        if (camo != null) {
            return camo.getLightBlock(level, pos);
        }
        // Unpainted paintable_wire is a full 1x1x1 solid cube (cube_all) -> 100% light blocking
        return level.getMaxLightLevel();
    }

    @Override
    protected boolean propagatesSkylightDown(BlockState state, BlockGetter level, BlockPos pos) {
        BlockState camo = getCamoState(level, pos);
        if (camo != null) {
            return camo.propagatesSkylightDown(level, pos);
        }
        return false;
    }

    @Override
    protected boolean useShapeForLightOcclusion(BlockState state) {
        return true;
    }

    @Override
    protected VoxelShape getOcclusionShape(BlockState state, BlockGetter level, BlockPos pos) {
        BlockState camo = getCamoState(level, pos);
        if (camo != null) {
            if (camo.is(Blocks.TINTED_GLASS)) {
                return Shapes.block();
            }
            return camo.canOcclude() ? camo.getOcclusionShape(level, pos) : Shapes.empty();
        }
        return Shapes.block();
    }

    @Override
    protected net.minecraft.world.ItemInteractionResult useItemOn(net.minecraft.world.item.ItemStack heldItem, BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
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
        ItemStack stack = player.getItemInHand(hand);

        // Покраска: клик блоком в руке -> копируем его вид (предмет НЕ забираем).
        if (stack.getItem() instanceof BlockItem blockItem) {
            Block toMimic = blockItem.getBlock();
            if (isPaintable(toMimic)) {
                if (!level.isClientSide && level.getBlockEntity(pos) instanceof PaintableWireBlockEntity be) {
                    be.setMimic(toMimic.defaultBlockState());
                    level.playSound(null, pos, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.BLOCKS, 0.7F, 1.4F);
                }
                return InteractionResult.sidedSuccess(level.isClientSide);
            }
        }

        return super.useWithoutItem(state, level, pos, player, hit);
    }

    private static boolean isPaintable(@Nullable Block b) {
        if (b == null) return false;
        BlockState s = b.defaultBlockState();
        // Только обычные модельные блоки; EntityBlock (мультиблоки/машины/трубы/провода) исключаем.
        return s.getRenderShape() == RenderShape.MODEL && !(b instanceof EntityBlock);
    }
}
