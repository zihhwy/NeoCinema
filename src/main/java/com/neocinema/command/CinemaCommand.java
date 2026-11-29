package com.neocinema.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.neocinema.block.CinemaScreenBlockEntity;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.network.ModNetwork;
import com.neocinema.server.LocalMediaHttpServer;
import com.neocinema.sync.CinemaPlaybackState;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Registers /cinema server commands for listing local videos and controlling screens remotely or via command blocks.
 */
public final class CinemaCommand {
    private CinemaCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("cinema")
                .then(Commands.literal("dm")
                        .then(Commands.argument("message", StringArgumentType.greedyString())
                                .executes(ctx -> sendNearestDanmaku(ctx.getSource(), StringArgumentType.getString(ctx, "message")))))
                .then(Commands.literal("danmaku")
                        .then(Commands.argument("message", StringArgumentType.greedyString())
                                .executes(ctx -> sendNearestDanmaku(ctx.getSource(), StringArgumentType.getString(ctx, "message")))))
                .then(Commands.literal("dmpos")
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .then(Commands.argument("message", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            BlockPos pos = BlockPosArgument.getLoadedBlockPos(ctx, "pos");
                                            CinemaScreenBlockEntity screen = getScreen(ctx.getSource(), pos);
                                            if (screen == null) return 0;
                                            String msg = StringArgumentType.getString(ctx, "message");
                                            ModNetwork.broadcastScreenDanmaku(
                                                    ctx.getSource().getLevel(),
                                                    pos,
                                                    ctx.getSource().getTextName(),
                                                    msg,
                                                    0x55EEFF
                                            );
                                            return 1;
                                        }))))
                .then(Commands.literal("list")
                        .requires(src -> src.hasPermission(NeoCinemaConfig.COMMON.controlPermissionLevel.get()))
                        .executes(ctx -> {
                            List<String> files = LocalMediaHttpServer.getInstance().listAvailableVideos();
                            if (files.isEmpty()) {
                                ctx.getSource().sendSuccess(() -> Component.literal(
                                        "§e[NeoCinema] 服务端目录 (" + NeoCinemaConfig.COMMON.localMediaDir.get() + ") 暂无视频文件。"), false);
                            } else {
                                StringBuilder sb = new StringBuilder("§a[NeoCinema] 服务端本地视频列表 (共 ").append(files.size()).append(" 个):");
                                for (String f : files) {
                                    sb.append("\n §7- §f").append(f).append(" §8(播放参数: local:").append(f).append(")");
                                }
                                ctx.getSource().sendSuccess(() -> Component.literal(sb.toString()), false);
                            }
                            return files.size();
                        }))
                .then(Commands.literal("play")
                        .requires(src -> src.hasPermission(NeoCinemaConfig.COMMON.controlPermissionLevel.get()))
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .then(Commands.argument("source", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            BlockPos pos = BlockPosArgument.getLoadedBlockPos(ctx, "pos");
                                            String source = StringArgumentType.getString(ctx, "source");
                                            CinemaScreenBlockEntity screen = getScreen(ctx.getSource(), pos);
                                            if (screen == null) return 0;
                                            screen.loadAndPlay(source);
                                            ctx.getSource().sendSuccess(() -> Component.literal(
                                                    "§a[NeoCinema] 已向幕布 (" + pos.toShortString() + ") 发送播放请求: §f" + source), true);
                                            return 1;
                                        }))))
                .then(Commands.literal("pause")
                        .requires(src -> src.hasPermission(NeoCinemaConfig.COMMON.controlPermissionLevel.get()))
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .executes(ctx -> {
                                    BlockPos pos = BlockPosArgument.getLoadedBlockPos(ctx, "pos");
                                    CinemaScreenBlockEntity screen = getScreen(ctx.getSource(), pos);
                                    if (screen == null) return 0;
                                    screen.pause();
                                    ctx.getSource().sendSuccess(() -> Component.literal("§e[NeoCinema] 已暂停播放"), true);
                                    return 1;
                                })))
                .then(Commands.literal("resume")
                        .requires(src -> src.hasPermission(NeoCinemaConfig.COMMON.controlPermissionLevel.get()))
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .executes(ctx -> {
                                    BlockPos pos = BlockPosArgument.getLoadedBlockPos(ctx, "pos");
                                    CinemaScreenBlockEntity screen = getScreen(ctx.getSource(), pos);
                                    if (screen == null) return 0;
                                    screen.resume();
                                    ctx.getSource().sendSuccess(() -> Component.literal("§a[NeoCinema] 已继续同步播放"), true);
                                    return 1;
                                })))
                .then(Commands.literal("stop")
                        .requires(src -> src.hasPermission(NeoCinemaConfig.COMMON.controlPermissionLevel.get()))
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .executes(ctx -> {
                                    BlockPos pos = BlockPosArgument.getLoadedBlockPos(ctx, "pos");
                                    CinemaScreenBlockEntity screen = getScreen(ctx.getSource(), pos);
                                    if (screen == null) return 0;
                                    screen.stop();
                                    ctx.getSource().sendSuccess(() -> Component.literal("§c[NeoCinema] 已停止放映"), true);
                                    return 1;
                                })))
                .then(Commands.literal("seek")
                        .requires(src -> src.hasPermission(NeoCinemaConfig.COMMON.controlPermissionLevel.get()))
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .then(Commands.argument("seconds", IntegerArgumentType.integer(0))
                                        .executes(ctx -> {
                                            BlockPos pos = BlockPosArgument.getLoadedBlockPos(ctx, "pos");
                                            int seconds = IntegerArgumentType.getInteger(ctx, "seconds");
                                            CinemaScreenBlockEntity screen = getScreen(ctx.getSource(), pos);
                                            if (screen == null) return 0;
                                            if (screen.getSnapshot().live()) {
                                                ctx.getSource().sendFailure(Component.literal("§c[NeoCinema] 实时直播流不支持跳转进度！"));
                                                return 0;
                                            }
                                            screen.seek(seconds * 1000L);
                                            ctx.getSource().sendSuccess(() -> Component.literal(
                                                    "§a[NeoCinema] 全服进度已同步跳转至 " + formatTime(seconds * 1000L)), true);
                                            return 1;
                                        }))))
                .then(Commands.literal("speed")
                        .requires(src -> src.hasPermission(NeoCinemaConfig.COMMON.controlPermissionLevel.get()))
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .then(Commands.argument("rate", FloatArgumentType.floatArg(0.25f, 3.0f))
                                        .executes(ctx -> {
                                            BlockPos pos = BlockPosArgument.getLoadedBlockPos(ctx, "pos");
                                            float rate = FloatArgumentType.getFloat(ctx, "rate");
                                            CinemaScreenBlockEntity screen = getScreen(ctx.getSource(), pos);
                                            if (screen == null) return 0;
                                            if (screen.getSnapshot().live()) {
                                                ctx.getSource().sendFailure(Component.literal("§c[NeoCinema] 实时直播流固定为 1.0x 原速！"));
                                                return 0;
                                            }
                                            screen.updatePlaybackSpeed(rate);
                                            ctx.getSource().sendSuccess(() -> Component.literal(
                                                    "§a[NeoCinema] 全服播放倍速已同步切换为 §b" + rate + "x"), true);
                                            return 1;
                                        }))))
                .then(Commands.literal("resync")
                        .requires(src -> src.hasPermission(NeoCinemaConfig.COMMON.controlPermissionLevel.get()))
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .executes(ctx -> {
                                    BlockPos pos = BlockPosArgument.getLoadedBlockPos(ctx, "pos");
                                    CinemaScreenBlockEntity screen = getScreen(ctx.getSource(), pos);
                                    if (screen == null) return 0;
                                    screen.resyncLiveStream();
                                    ctx.getSource().sendSuccess(() -> Component.literal("§a[NeoCinema] 已重新同步/刷新幕布流媒体"), true);
                                    return 1;
                                })))
                .then(Commands.literal("size")
                        .requires(src -> src.hasPermission(NeoCinemaConfig.COMMON.controlPermissionLevel.get()))
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .then(Commands.argument("width", IntegerArgumentType.integer(1, 64))
                                        .then(Commands.argument("height", IntegerArgumentType.integer(1, 36))
                                                 .executes(ctx -> {
                                                    BlockPos pos = BlockPosArgument.getLoadedBlockPos(ctx, "pos");
                                                    int w = IntegerArgumentType.getInteger(ctx, "width");
                                                    int h = IntegerArgumentType.getInteger(ctx, "height");
                                                    CinemaScreenBlockEntity screen = getScreen(ctx.getSource(), pos);
                                                    if (screen == null) return 0;
                                                    screen.updateScreenGeometry(w, h, screen.getSnapshot().keepAspectRatio());
                                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                                            "§a[NeoCinema] 幕布尺寸已调整为 " + w + "x" + h + " 格"), true);
                                                    return 1;
                                                })))))
                .then(Commands.literal("volume")
                        .requires(src -> src.hasPermission(NeoCinemaConfig.COMMON.controlPermissionLevel.get()))
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .then(Commands.argument("volume", FloatArgumentType.floatArg(0.0f, 2.0f))
                                        .executes(ctx -> {
                                            BlockPos pos = BlockPosArgument.getLoadedBlockPos(ctx, "pos");
                                            float vol = FloatArgumentType.getFloat(ctx, "volume");
                                            CinemaScreenBlockEntity screen = getScreen(ctx.getSource(), pos);
                                            if (screen == null) return 0;
                                            CinemaPlaybackState st = screen.getSnapshot();
                                            screen.updateAudioAndLoop(vol, st.audioRange(), st.loop());
                                            ctx.getSource().sendSuccess(() -> Component.literal(
                                                    "§a[NeoCinema] 幕布音量已设置为 " + Math.round(vol * 100) + "%"), true);
                                            return 1;
                                        }))))
                .then(Commands.literal("status")
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .executes(ctx -> {
                                    BlockPos pos = BlockPosArgument.getLoadedBlockPos(ctx, "pos");
                                    CinemaScreenBlockEntity screen = getScreen(ctx.getSource(), pos);
                                    if (screen == null) return 0;
                                    CinemaPlaybackState st = screen.getSnapshot();
                                    long cur = st.computePositionMs(System.currentTimeMillis());
                                    String progressStr = st.live()
                                            ? "§c🔴 实时直播 (LIVE)"
                                            : ("§f" + formatTime(cur) + " / " + (st.durationMs() > 0 ? formatTime(st.durationMs()) : "未知")
                                                    + " §7(倍速 " + st.effectiveSpeed() + "x)");
                                    String msg = "§b[NeoCinema] 幕布状态 (" + pos.toShortString() + "):\n"
                                            + " §7标题: §f" + (st.title().isBlank() ? "空闲" : st.title()) + "\n"
                                            + " §7状态: " + (st.resolving() ? "§e解析中" : (st.playing() ? "§a播放中" : "§6已暂停/停止")) + "\n"
                                            + " §7同步进度: " + progressStr + "\n"
                                            + " §7幕布尺寸: §f" + st.screenWidth() + "x" + st.screenHeight()
                                            + " (音量 " + Math.round(st.volume() * 100) + "%, 范围 " + st.audioRange() + "格)";
                                    ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
                                    return 1;
                                })))
        );
    }

    private static int sendNearestDanmaku(CommandSourceStack source, String message) {
        ServerLevel level = source.getLevel();
        Vec3 origin = source.getPosition();
        int centerChunkX = ((int) Math.floor(origin.x)) >> 4;
        int centerChunkZ = ((int) Math.floor(origin.z)) >> 4;

        BlockPos nearestPos = null;
        double bestDistSq = 128.0D * 128.0D;
        for (int dx = -8; dx <= 8; dx++) {
            for (int dz = -8; dz <= 8; dz++) {
                int cx = centerChunkX + dx;
                int cz = centerChunkZ + dz;
                if (!level.hasChunk(cx, cz)) continue;
                LevelChunk chunk = level.getChunk(cx, cz);
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (be instanceof CinemaScreenBlockEntity screenBe) {
                        double dSq = be.getBlockPos().getCenter().distanceToSqr(origin);
                        // Prefer actively playing screens if multiple exist nearby
                        if (screenBe.getSnapshot().hasPlayableStream()) {
                            dSq *= 0.25D;
                        }
                        if (dSq < bestDistSq) {
                            bestDistSq = dSq;
                            nearestPos = be.getBlockPos();
                        }
                    }
                }
            }
        }

        if (nearestPos == null) {
            source.sendFailure(Component.literal("§c[NeoCinema] 附近 128 格内没有找到放映幕布！"));
            return 0;
        }
        ModNetwork.broadcastScreenDanmaku(level, nearestPos, source.getTextName(), message, 0x55EEFF);
        return 1;
    }

    private static CinemaScreenBlockEntity getScreen(CommandSourceStack source, BlockPos pos) {
        BlockEntity be = source.getLevel().getBlockEntity(pos);
        if (be instanceof CinemaScreenBlockEntity screen) {
            return screen;
        }
        source.sendFailure(Component.literal("§c[NeoCinema] 坐标 " + pos.toShortString() + " 处不是放映幕布控制器方块！"));
        return null;
    }

    public static String formatTime(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        long hours = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        if (hours > 0) {
            return String.format("%d:%02d:%02d", hours, mins, secs);
        }
        return String.format("%02d:%02d", mins, secs);
    }
}
