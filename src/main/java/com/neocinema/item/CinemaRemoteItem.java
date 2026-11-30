package com.neocinema.item;

import com.neocinema.block.CinemaProjectorBlock;
import com.neocinema.block.CinemaScreenBlock;
import com.neocinema.block.CinemaScreenBlockEntity;
import com.neocinema.block.CinemaScreenPartBlock;
import com.neocinema.block.CinemaSpeakerBlock;
import com.neocinema.block.CinemaSpeakerBlockEntity;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.sync.SpeakerChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;

/**
 * Handheld Cinema Remote Control item.
 * - Right-click on a CinemaScreenBlock (or any CinemaScreenPartBlock panel) to pair!
 * - Right-click in the air from anywhere to open the paired screen's full CinemaControlScreen GUI!
 * - Sneak (Shift) + Right-click in the air to instantly toggle Play / Pause!
 */
public class CinemaRemoteItem extends Item {
    private static final String TAG_PAIRED = "NeoCinemaPaired";
    private static final String TAG_DIM = "Dimension";
    private static final String TAG_X = "ScreenX";
    private static final String TAG_Y = "ScreenY";
    private static final String TAG_Z = "ScreenZ";

    public CinemaRemoteItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult onItemUseFirst(ItemStack stack, UseOnContext context) {
        var block = context.getLevel().getBlockState(context.getClickedPos()).getBlock();
        if (block instanceof CinemaScreenBlock || block instanceof CinemaScreenPartBlock
                || block instanceof CinemaProjectorBlock) {
            return useOn(context);
        }
        return InteractionResult.PASS;
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        BlockPos clickedPos = context.getClickedPos();
        BlockState state = level.getBlockState(clickedPos);
        Player player = context.getPlayer();
        if (player == null) {
            return InteractionResult.PASS;
        }

        BlockPos targetControllerPos = null;
        if (state.getBlock() instanceof CinemaScreenBlock) {
            targetControllerPos = clickedPos;
        } else if (state.getBlock() instanceof CinemaScreenPartBlock) {
            targetControllerPos = CinemaScreenPartBlock.findOwningController(level, clickedPos, state.getValue(CinemaScreenPartBlock.FACING));
        }

        if (targetControllerPos != null) {
            if (!level.isClientSide) {
                int requiredPerm = NeoCinemaConfig.COMMON.controlPermissionLevel.get();
                if (!player.hasPermissions(requiredPerm)) {
                    player.displayClientMessage(Component.literal("§c[NeoCinema] 你没有配对此放映幕布的权限！"), true);
                    return InteractionResult.CONSUME;
                }
                ItemStack stack = context.getItemInHand();
                savePairing(stack, level.dimension(), targetControllerPos);
                level.playSound(null, player.blockPosition(), SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 0.7F, 1.3F);
                player.displayClientMessage(Component.literal(
                        "§a✔ 遥控器已成功配对放映幕布 §f[" + targetControllerPos.toShortString() + "] §7(右键远程打开面板 / Shift+右键快捷暂停)"),
                        true
                );
            }
            return InteractionResult.sidedSuccess(level.isClientSide);
        }

        if (state.getBlock() instanceof CinemaProjectorBlock) {
            if (!level.isClientSide) {
                ItemStack stack = context.getItemInHand();
                CompoundTag tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
                boolean paired = isPaired(stack);
                if (paired && !level.dimension().location().toString().equals(tag.getString(TAG_DIM))) {
                    player.displayClientMessage(Component.translatable("message.neocinema.projector.missing"), true);
                } else {
                    BlockPos screenPos = paired
                            ? new BlockPos(tag.getInt(TAG_X), tag.getInt(TAG_Y), tag.getInt(TAG_Z))
                            : null;
                    CinemaProjectorBlock.pair(level, clickedPos, player, screenPos);
                }
            }
            return InteractionResult.sidedSuccess(level.isClientSide);
        }

        // Right-clicking a CinemaSpeakerBlock with a paired remote binds that speaker to the remote's paired screen!
        if (state.getBlock() instanceof CinemaSpeakerBlock) {
            ItemStack stack = context.getItemInHand();
            if (!isPaired(stack)) {
                if (!level.isClientSide) {
                    player.displayClientMessage(Component.literal("§e请先拿遥控器对准【放映幕布】右键配对，再来右键绑定音响！"), true);
                }
                return InteractionResult.sidedSuccess(level.isClientSide);
            }
            if (!level.isClientSide && level instanceof ServerLevel serverLevel
                    && level.getBlockEntity(clickedPos) instanceof CinemaSpeakerBlockEntity speakerBe) {
                int requiredPerm = NeoCinemaConfig.COMMON.controlPermissionLevel.get();
                if (!player.hasPermissions(requiredPerm)) {
                    player.displayClientMessage(Component.literal("§c[NeoCinema] 你没有绑定影院音响的权限！"), true);
                    return InteractionResult.CONSUME;
                }
                CompoundTag tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
                BlockPos pairedScreenPos = new BlockPos(tag.getInt(TAG_X), tag.getInt(TAG_Y), tag.getInt(TAG_Z));
                SpeakerChannel ch = speakerBe.getChannel();
                if (serverLevel.isLoaded(pairedScreenPos)
                        && serverLevel.getBlockEntity(pairedScreenPos) instanceof CinemaScreenBlockEntity screenBe) {
                    ch = CinemaSpeakerBlock.inferChannelForPosition(speakerBe.getSpeakerType(), screenBe, clickedPos);
                }
                speakerBe.bindToScreen(pairedScreenPos, ch);
                level.playSound(null, clickedPos, SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.BLOCKS, 0.7F, 1.35F);
                player.displayClientMessage(Component.literal(
                        "§a✔ 已将该音响绑定至幕布 §f[" + pairedScreenPos.toShortString() + "] §7· 声道: "
                                + ch.coloredLabel() + " §8(空手右键音响可改声道)"),
                        true
                );
            }
            return InteractionResult.sidedSuccess(level.isClientSide);
        }

        // If right-clicked on an ordinary block (like a chair/floor while seated) and already paired, trigger remote control!
        ItemStack stack = context.getItemInHand();
        if (isPaired(stack)) {
            InteractionResultHolder<ItemStack> res = use(level, player, context.getHand());
            return res.getResult();
        }
        return InteractionResult.PASS;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand usedHand) {
        ItemStack stack = player.getItemInHand(usedHand);
        if (!isPaired(stack)) {
            if (!level.isClientSide) {
                player.displayClientMessage(Component.literal("§e[NeoCinema] 遥控器尚未配对！请先对准【放映幕布控制器】右键完成配对。"), true);
            }
            return InteractionResultHolder.fail(stack);
        }

        if (level.isClientSide) {
            return InteractionResultHolder.success(stack);
        }

        if (!(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResultHolder.consume(stack);
        }

        int requiredPerm = NeoCinemaConfig.COMMON.controlPermissionLevel.get();
        if (!serverPlayer.hasPermissions(requiredPerm)) {
            serverPlayer.displayClientMessage(Component.literal("§c[NeoCinema] 你没有远程控制此放映幕布的权限！"), true);
            return InteractionResultHolder.consume(stack);
        }

        CompoundTag tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        String dimStr = tag.getString(TAG_DIM);
        BlockPos screenPos = new BlockPos(tag.getInt(TAG_X), tag.getInt(TAG_Y), tag.getInt(TAG_Z));

        ResourceLocation dimLoc = ResourceLocation.tryParse(dimStr);
        if (dimLoc == null || !level.dimension().location().equals(dimLoc)) {
            serverPlayer.displayClientMessage(Component.literal("§c[NeoCinema] 配对的幕布不在当前维度 (" + dimStr + ")！"), true);
            return InteractionResultHolder.consume(stack);
        }

        ServerLevel serverLevel = serverPlayer.serverLevel();
        if (!serverLevel.isLoaded(screenPos)) {
            serverPlayer.displayClientMessage(Component.literal("§e[NeoCinema] 配对的幕布所在区块未加载 [" + screenPos.toShortString() + "]，请靠近一些再试。"), true);
            return InteractionResultHolder.consume(stack);
        }

        if (!(serverLevel.getBlockEntity(screenPos) instanceof CinemaScreenBlockEntity screenBe)) {
            serverPlayer.displayClientMessage(Component.literal("§c[NeoCinema] 配对坐标 [" + screenPos.toShortString() + "] 处的放映幕布已被拆除，请重新配对！"), true);
            return InteractionResultHolder.consume(stack);
        }

        if (player.isShiftKeyDown()) {
            // Quick Play/Pause shortcut when sneaking!
            screenBe.togglePlayPause();
            boolean nowPlaying = screenBe.getSnapshot().playing();
            level.playSound(null, player.blockPosition(), SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.PLAYERS, 0.5F, nowPlaying ? 1.2F : 0.9F);
            serverPlayer.displayClientMessage(Component.literal(
                    nowPlaying ? "§a▶ [遥控器] 已恢复全服同步播放" : "§e⏸ [遥控器] 已暂停全服播放"), true);
            return InteractionResultHolder.consume(stack);
        }

        // Normal Right-Click -> Open full CinemaControlScreen GUI remotely!
        BlockState controllerState = serverLevel.getBlockState(screenPos);
        if (controllerState.getBlock() instanceof CinemaScreenBlock controllerBlock) {
            controllerBlock.openConsoleForPlayer(serverLevel, screenPos, serverPlayer);
        }
        return InteractionResultHolder.consume(stack);
    }

    @Override
    public boolean isFoil(ItemStack stack) {
        return isPaired(stack) || super.isFoil(stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltipComponents, TooltipFlag tooltipFlag) {
        if (isPaired(stack)) {
            CompoundTag tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
            int x = tag.getInt(TAG_X);
            int y = tag.getInt(TAG_Y);
            int z = tag.getInt(TAG_Z);
            String dim = tag.getString(TAG_DIM);
            tooltipComponents.add(Component.literal("§a● 已配对幕布: §f(" + x + ", " + y + ", " + z + ")"));
            tooltipComponents.add(Component.literal("§8  维度: " + dim));
            tooltipComponents.add(Component.literal("§7右键: §f远程打开同步放映台"));
            tooltipComponents.add(Component.literal("§7Shift+右键: §f快捷暂停 / 继续播放"));
        } else {
            tooltipComponents.add(Component.literal("§e○ 未配对"));
            tooltipComponents.add(Component.literal("§7对准【放映幕布控制器】或幕布右键即可配对"));
        }
    }

    public static boolean isPaired(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data != null && data.contains(TAG_PAIRED) && data.copyTag().getBoolean(TAG_PAIRED);
    }

    private static void savePairing(ItemStack stack, ResourceKey<Level> dimension, BlockPos pos) {
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
            tag.putBoolean(TAG_PAIRED, true);
            tag.putString(TAG_DIM, dimension.location().toString());
            tag.putInt(TAG_X, pos.getX());
            tag.putInt(TAG_Y, pos.getY());
            tag.putInt(TAG_Z, pos.getZ());
        });
    }
}
