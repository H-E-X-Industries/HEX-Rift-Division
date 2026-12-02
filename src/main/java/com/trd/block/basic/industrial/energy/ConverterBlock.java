package com.trd.block.basic.industrial.energy;


import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;
import com.trd.api.energy.EnergyNetworkManager;
import com.trd.block.entity.ModBlockEntities;
import com.trd.block.entity.industrial.energy.ConverterBlockEntity;
import com.trd.item.ModItems;

public class ConverterBlock extends BaseEntityBlock {
    public static final com.mojang.serialization.MapCodec<ConverterBlock> CODEC = simpleCodec(ConverterBlock::new);
    @Override
    protected com.mojang.serialization.MapCodec<? extends BaseEntityBlock> codec() { return CODEC; }

    public ConverterBlock(Properties properties) {
        super(properties);
    }

    // --- ВАЖНО: УВЕДОМЛЕНИЕ СЕТИ ПРИ УСТАНОВКЕ ---
    @Override
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean isMoving) {
        super.onPlace(state, level, pos, oldState, isMoving);
        if (!level.isClientSide && !state.is(oldState.getBlock())) {
            level.invalidateCapabilities(pos);
            EnergyNetworkManager.get((ServerLevel) level).refreshNode(pos);
            level.updateNeighborsAt(pos, state.getBlock());
        }
    }

    // --- ВАЖНО: УВЕДОМЛЕНИЕ СЕТИ ПРИ УДАЛЕНИИ ---
    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean isMoving) {
        boolean blockChanged = !state.is(newState.getBlock());
        super.onRemove(state, level, pos, newState, isMoving);
        if (blockChanged && !level.isClientSide) {
            level.invalidateCapabilities(pos);
            EnergyNetworkManager.get((ServerLevel) level).removeNode(pos);
            level.updateNeighborsAt(pos, state.getBlock());
        }
    }

    // --- ВЗАИМОДЕЙСТВИЕ (Твой код с отверткой) ---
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

        if (stack.getItem() instanceof com.trd.item.tools.ScrewdriverItem) {
            if (!level.isClientSide) {
                BlockEntity be = level.getBlockEntity(pos);
                if (be instanceof ConverterBlockEntity converter) {

                    if (player.isShiftKeyDown()) {
                        converter.cycleMode();
                        player.sendSystemMessage(Component.literal("§b[Converter] §fMode: §e" + converter.getModeName()));
                    } else {
                        converter.cycleLimit();
                        long limit = converter.getCurrentLimit();
                        String limitText = (limit == Integer.MAX_VALUE) ? "MAX" : String.format("%,d", limit);
                        player.sendSystemMessage(Component.literal("§e[Converter] §fTransfer Rate: §a" + limitText + " HE/t"));
                    }
                }
            }
            return InteractionResult.sidedSuccess(level.isClientSide);
        }

        return super.useWithoutItem(state, level, pos, player, hit);
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new ConverterBlockEntity(pos, state);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide) return null;
        return createTickerHelper(type, ModBlockEntities.CONVERTER_BE.get(), ConverterBlockEntity::serverTick);
    }
}