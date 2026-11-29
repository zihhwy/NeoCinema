package com.neocinema.item;

import com.neocinema.block.CinemaAmplifierBlock;
import com.neocinema.block.CinemaAmplifierBlockEntity;
import com.neocinema.block.CinemaScreenBlock;
import com.neocinema.block.CinemaScreenBlockEntity;
import com.neocinema.block.CinemaScreenPartBlock;
import com.neocinema.block.CinemaSpeakerBlock;
import com.neocinema.block.CinemaSpeakerBlockEntity;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.sync.SpeakerChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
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
 * Acoustic Wiring & Tuning Pliers ("音频调音线钳"):
 * 1) Right-click AV Amplifier -> selects that Amplifier as active wiring hub
 * 2) Right-click Cinema Screen -> connects selected Amplifier's input signal to that Screen
 * 3) Right-click Main Speaker / Subwoofer / Surround Speaker -> wires speaker to selected Amplifier (Shift+Right-click disconnects)
 * 4) Holding this item renders live 3D color-coded signal lines & channel badges across the cinema!
 */
public class AudioTunerItem extends Item {
    private static final String TAG_HAS_AMP = "HasSelectedAmp";
    private static final String TAG_AMP_X = "AmpX";
    private static final String TAG_AMP_Y = "AmpY";
    private static final String TAG_AMP_Z = "AmpZ";

    public AudioTunerItem(Properties properties) {
        super(properties);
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

        boolean isAmp = state.getBlock() instanceof CinemaAmplifierBlock;
        boolean isSpeaker = state.getBlock() instanceof CinemaSpeakerBlock;
        BlockPos screenCtrlPos = null;
        if (state.getBlock() instanceof CinemaScreenBlock) {
            screenCtrlPos = clickedPos;
        } else if (state.getBlock() instanceof CinemaScreenPartBlock) {
            screenCtrlPos = CinemaScreenPartBlock.findOwningController(level, clickedPos, state.getValue(CinemaScreenPartBlock.FACING));
        }

        if (!isAmp && !isSpeaker && screenCtrlPos == null) {
            return InteractionResult.PASS;
        }

        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }

        if (!(level instanceof ServerLevel serverLevel)) {
            return InteractionResult.CONSUME;
        }

        int reqPerm = NeoCinemaConfig.COMMON.controlPermissionLevel.get();
        if (!player.hasPermissions(reqPerm)) {
            player.displayClientMessage(Component.literal("§c[NeoCinema] 你没有使用音频调音线钳布线的权限！"), true);
            return InteractionResult.CONSUME;
        }

        ItemStack stack = context.getItemInHand();

        // 1. Clicking an AV Amplifier selects it as the active hub
        if (isAmp) {
            saveSelectedAmp(stack, clickedPos);
            level.playSound(null, clickedPos, SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.BLOCKS, 0.7F, 1.4F);
            player.displayClientMessage(Component.literal(
                    "§b✔ 已选定 AV功放主机 §f[" + clickedPos.toShortString() + "] §7— 请继续右键幕布或各音箱完成布线"),
                    true
            );
            return InteractionResult.CONSUME;
        }

        BlockPos selectedAmpPos = getSelectedAmp(stack);
        if (selectedAmpPos == null) {
            player.displayClientMessage(Component.literal("§e请先用【音频调音线钳】右键点击一台【AV功放主机】选定中枢！"), true);
            return InteractionResult.CONSUME;
        }

        if (selectedAmpPos.distSqr(clickedPos) > 96.0D * 96.0D) {
            player.displayClientMessage(Component.literal("§c布线距离过远（超过 96 格），请将功放安装在影厅附近！"), true);
            return InteractionResult.CONSUME;
        }

        if (!serverLevel.isLoaded(selectedAmpPos)
                || !(serverLevel.getBlockEntity(selectedAmpPos) instanceof CinemaAmplifierBlockEntity ampBe)) {
            player.displayClientMessage(Component.literal("§c选定的 AV功放主机 [" + selectedAmpPos.toShortString() + "] 不存在或已被拆除！"), true);
            return InteractionResult.CONSUME;
        }

        // 2. Clicking a Cinema Screen links the selected Amplifier to that Screen
        if (screenCtrlPos != null) {
            ampBe.linkToScreen(screenCtrlPos);
            level.playSound(null, clickedPos, SoundEvents.ANVIL_USE, SoundSource.BLOCKS, 0.35F, 1.8F);
            player.displayClientMessage(Component.literal(
                    "§a✔ 音频信号总线已接通：银幕 §f[" + screenCtrlPos.toShortString() + "] §7➔ AV功放 §f[" + selectedAmpPos.toShortString() + "]"),
                    true
            );
            return InteractionResult.CONSUME;
        }

        // 3. Clicking a Speaker wires (or Shift+Right-Click unwires) it to the selected Amplifier
        if (serverLevel.getBlockEntity(clickedPos) instanceof CinemaSpeakerBlockEntity speakerBe) {
            if (player.isShiftKeyDown()) {
                speakerBe.disconnectAll();
                level.playSound(null, clickedPos, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.BLOCKS, 0.6F, 0.8F);
                player.displayClientMessage(Component.literal("§e已断开该音箱的音频线缆"), true);
                return InteractionResult.CONSUME;
            }
            CinemaScreenBlockEntity linkedScr = ampBe.getBoundScreenPos() != null
                    && serverLevel.isLoaded(ampBe.getBoundScreenPos())
                    && serverLevel.getBlockEntity(ampBe.getBoundScreenPos()) instanceof CinemaScreenBlockEntity s ? s : null;
            SpeakerChannel ch = speakerBe.getChannel();
            if (speakerBe.getBoundAmplifierPos() == null && speakerBe.getBoundScreenPos() == null) {
                ch = CinemaSpeakerBlock.inferChannelForPosition(speakerBe.getSpeakerType(), linkedScr, clickedPos);
            }
            speakerBe.bindToAmplifier(selectedAmpPos, ch);
            level.playSound(null, clickedPos, SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.BLOCKS, 0.65F, 1.3F);
            player.displayClientMessage(Component.literal(
                    "§a✔ 已接入功放 §f[" + selectedAmpPos.toShortString() + "] §7· "
                            + speakerBe.getSpeakerType().displayName() + " " + speakerBe.getChannel().coloredLabel()),
                    true
            );
        }
        return InteractionResult.CONSUME;
    }

    private static void saveSelectedAmp(ItemStack stack, BlockPos pos) {
        CompoundTag tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        tag.putBoolean(TAG_HAS_AMP, true);
        tag.putInt(TAG_AMP_X, pos.getX());
        tag.putInt(TAG_AMP_Y, pos.getY());
        tag.putInt(TAG_AMP_Z, pos.getZ());
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    public static BlockPos getSelectedAmp(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        if (cd == null) return null;
        CompoundTag tag = cd.copyTag();
        if (!tag.getBoolean(TAG_HAS_AMP)) return null;
        return new BlockPos(tag.getInt(TAG_AMP_X), tag.getInt(TAG_AMP_Y), tag.getInt(TAG_AMP_Z));
    }

    @Override
    public boolean isFoil(ItemStack stack) {
        return getSelectedAmp(stack) != null || super.isFoil(stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltipComponents, TooltipFlag tooltipFlag) {
        BlockPos amp = getSelectedAmp(stack);
        if (amp != null) {
            tooltipComponents.add(Component.literal("§b当前选定功放: §f[" + amp.toShortString() + "]"));
        } else {
            tooltipComponents.add(Component.literal("§7未选定功放（右键【AV功放主机】开始布线）"));
        }
        tooltipComponents.add(Component.literal("§8• 手持时自动在世界内显示 3D 彩色声道布线图"));
        tooltipComponents.add(Component.literal("§8• 右键幕布/音箱：接入当前功放 | Shift+右键音箱：断开接线"));
    }
}
