package com.neocinema.block;

import com.mojang.serialization.MapCodec;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.sync.SpeakerChannel;
import com.neocinema.sync.SpeakerType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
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
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Unified speaker block supporting all 3 realistic cinema speaker types:
 * - MAIN_TOWER (落地主音箱): Left / Right main high-output stereo towers (high-pass crossover when Subwoofer active)
 * - SUBWOOFER (影院重低音炮): Dedicated LFE low-pass (<140Hz) chest-rumbling sub-bass cabinet
 * - SURROUND_WALL (中置/环绕音箱): Center Vocal dialogue enhancer (C) or Left/Right/Rear Surround monitors (SL/SR)
 */
public class CinemaSpeakerBlock extends BaseEntityBlock {
    public static final MapCodec<CinemaSpeakerBlock> CODEC = simpleCodec(p -> new CinemaSpeakerBlock(SpeakerType.SURROUND_WALL, p));
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;

    private static final VoxelShape WALL_NORTH = Block.box(2.0D, 0.0D, 3.0D, 14.0D, 16.0D, 16.0D);
    private static final VoxelShape WALL_SOUTH = Block.box(2.0D, 0.0D, 0.0D, 14.0D, 16.0D, 13.0D);
    private static final VoxelShape WALL_WEST = Block.box(3.0D, 0.0D, 2.0D, 16.0D, 16.0D, 14.0D);
    private static final VoxelShape WALL_EAST = Block.box(0.0D, 0.0D, 2.0D, 13.0D, 16.0D, 14.0D);

    private static final VoxelShape MAIN_TOWER_SHAPE = Block.box(2.0D, 0.0D, 2.0D, 14.0D, 16.0D, 14.0D);
    private static final VoxelShape SUBWOOFER_SHAPE = Block.box(1.0D, 0.0D, 1.0D, 15.0D, 14.0D, 15.0D);

    private final SpeakerType speakerType;

    public CinemaSpeakerBlock(SpeakerType speakerType, Properties properties) {
        super(properties);
        this.speakerType = speakerType;
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    public SpeakerType getSpeakerType() {
        return speakerType;
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        if (speakerType == SpeakerType.MAIN_TOWER) {
            return MAIN_TOWER_SHAPE;
        }
        if (speakerType == SpeakerType.SUBWOOFER) {
            return SUBWOOFER_SHAPE;
        }
        return switch (state.getValue(FACING)) {
            case SOUTH -> WALL_SOUTH;
            case WEST -> WALL_WEST;
            case EAST -> WALL_EAST;
            default -> WALL_NORTH;
        };
    }

    @Nullable
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return this.defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(FACING)));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new CinemaSpeakerBlockEntity(pos, state);
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (level instanceof ServerLevel serverLevel && level.getBlockEntity(pos) instanceof CinemaSpeakerBlockEntity speakerBe) {
            // 1. Prefer connecting to nearest AV Amplifier within 48 blocks!
            CinemaAmplifierBlockEntity nearestAmp = findNearestAmplifier(serverLevel, pos, 48.0D);
            if (nearestAmp != null) {
                CinemaScreenBlockEntity linkedScr = nearestAmp.getBoundScreenPos() != null
                        && serverLevel.isLoaded(nearestAmp.getBoundScreenPos())
                        && serverLevel.getBlockEntity(nearestAmp.getBoundScreenPos()) instanceof CinemaScreenBlockEntity s ? s : null;
                SpeakerChannel autoCh = inferChannelForPosition(speakerType, linkedScr, pos);
                speakerBe.bindToAmplifier(nearestAmp.getBlockPos(), autoCh);
                if (placer instanceof Player p) {
                    p.displayClientMessage(Component.literal(
                            "§a✔ " + speakerType.displayName() + "已并入 AV功放 §f[" + nearestAmp.getBlockPos().toShortString()
                                    + "] §7· 声道: " + autoCh.coloredLabel()),
                            true
                    );
                }
                return;
            }

            // 2. Fallback: connect directly to nearest Cinema Screen within 48 blocks
            CinemaScreenBlockEntity nearestScreen = CinemaAmplifierBlock.findNearestScreen(serverLevel, pos, 48.0D);
            if (nearestScreen != null) {
                SpeakerChannel autoCh = inferChannelForPosition(speakerType, nearestScreen, pos);
                speakerBe.bindToScreen(nearestScreen.getBlockPos(), autoCh);
                if (placer instanceof Player p) {
                    p.displayClientMessage(Component.literal(
                            "§a✔ " + speakerType.displayName() + "已直连幕布 §f[" + nearestScreen.getBlockPos().toShortString()
                                    + "] §7· 声道: " + autoCh.coloredLabel()),
                            true
                    );
                }
            } else if (placer instanceof Player p) {
                p.displayClientMessage(Component.literal(
                        "§e提示: 可使用【音频调音线钳】将此音箱接入 AV 功放主机"),
                        true
                );
            }
        }
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hitResult) {
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        int requiredPerm = NeoCinemaConfig.COMMON.controlPermissionLevel.get();
        if (!player.hasPermissions(requiredPerm)) {
            player.displayClientMessage(Component.literal("§c[NeoCinema] 你没有调整音响的权限！"), true);
            return InteractionResult.CONSUME;
        }
        if (level.getBlockEntity(pos) instanceof CinemaSpeakerBlockEntity speakerBe) {
            String targetDesc = speakerBe.getBoundAmplifierPos() != null
                    ? (" §7[功放 " + speakerBe.getBoundAmplifierPos().toShortString() + "]")
                    : (speakerBe.getBoundScreenPos() != null
                            ? (" §7[直连幕布 " + speakerBe.getBoundScreenPos().toShortString() + "]")
                            : " §e[未接线]");

            if (speakerType == SpeakerType.SUBWOOFER) {
                level.playSound(null, pos, SoundEvents.NOTE_BLOCK_BASEDRUM.value(), SoundSource.BLOCKS, 1.1F, 0.55F);
                player.displayClientMessage(Component.literal(
                        "💥 影院重低音炮 (LFE 低通分频 <140Hz)" + targetDesc), true);
                return InteractionResult.CONSUME;
            }

            SpeakerChannel next = speakerBe.cycleChannel();
            level.playSound(null, pos, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.BLOCKS, 0.6F, 1.25F);
            player.displayClientMessage(Component.literal(
                    "🔊 " + speakerType.displayName() + "声道切换为: " + next.coloredLabel() + targetDesc), true);
        }
        return InteractionResult.CONSUME;
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        if (!state.is(newState.getBlock())) {
            if (!level.isClientSide && level.getBlockEntity(pos) instanceof CinemaSpeakerBlockEntity speakerBe) {
                speakerBe.notifyRemoved();
            }
        }
        super.onRemove(state, level, pos, newState, movedByPiston);
    }

    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> tooltipComponents, TooltipFlag tooltipFlag) {
        switch (speakerType) {
            case MAIN_TOWER -> {
                tooltipComponents.add(Component.literal("§7高功率双单元落地主音箱，摆放在银幕左右两侧"));
                tooltipComponents.add(Component.literal("§8• 空手右键：切换 左主声道(L) / 右主声道(R)"));
                tooltipComponents.add(Component.literal("§8• 接入低音炮后自动开启高通分频，中高音更通透"));
            }
            case SUBWOOFER -> {
                tooltipComponents.add(Component.literal("§7大口径 LFE 影院重低音炮，硬件低通滤波只出深沉重低音"));
                tooltipComponents.add(Component.literal("§8• 建议摆放在银幕前排地面或影厅墙角"));
                tooltipComponents.add(Component.literal("§8• 可在【AV功放主机】面板独立调节重低音推力"));
            }
            case SURROUND_WALL -> {
                tooltipComponents.add(Component.literal("§7多功能中置人声箱 / 侧后墙环绕卫星音箱"));
                tooltipComponents.add(Component.literal("§8• 空手右键：切换 中置人声(C) / 左环绕(L) / 右环绕(R) / 混合(M)"));
                tooltipComponents.add(Component.literal("§8• 设为中置放银幕正下方可显著提升电影人物对白清晰度"));
            }
        }
    }

    public static SpeakerChannel inferChannelForPosition(SpeakerType type,
                                                         @Nullable CinemaScreenBlockEntity screenBe,
                                                         BlockPos speakerPos) {
        if (type == SpeakerType.SUBWOOFER) {
            return SpeakerChannel.SUBWOOFER;
        }
        if (screenBe == null) {
            return type == SpeakerType.MAIN_TOWER ? SpeakerChannel.LEFT : SpeakerChannel.CENTER;
        }
        BlockState bs = screenBe.getBlockState();
        if (!bs.hasProperty(CinemaScreenBlock.FACING)) {
            return type == SpeakerType.MAIN_TOWER ? SpeakerChannel.LEFT : SpeakerChannel.CENTER;
        }
        Direction facing = bs.getValue(CinemaScreenBlock.FACING);
        Direction audienceRight = facing.getCounterClockWise();
        int dx = speakerPos.getX() - screenBe.getBlockPos().getX();
        int dz = speakerPos.getZ() - screenBe.getBlockPos().getZ();
        int projAudienceRight = dx * audienceRight.getStepX() + dz * audienceRight.getStepZ();

        if (type == SpeakerType.MAIN_TOWER) {
            return projAudienceRight >= 0 ? SpeakerChannel.RIGHT : SpeakerChannel.LEFT;
        }
        if (projAudienceRight <= -2) {
            return SpeakerChannel.LEFT;
        }
        if (projAudienceRight >= 2) {
            return SpeakerChannel.RIGHT;
        }
        return SpeakerChannel.CENTER;
    }

    @Nullable
    public static CinemaAmplifierBlockEntity findNearestAmplifier(ServerLevel level, BlockPos origin, double maxRadius) {
        int cx0 = origin.getX() >> 4;
        int cz0 = origin.getZ() >> 4;
        int chunkRadius = ((int) Math.ceil(maxRadius)) >> 4;
        CinemaAmplifierBlockEntity best = null;
        double bestDistSq = maxRadius * maxRadius;

        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                int cx = cx0 + dx;
                int cz = cz0 + dz;
                if (!level.hasChunk(cx, cz)) continue;
                LevelChunk chunk = level.getChunk(cx, cz);
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (be instanceof CinemaAmplifierBlockEntity ampBe) {
                        double dSq = be.getBlockPos().distSqr(origin);
                        if (dSq < bestDistSq) {
                            bestDistSq = dSq;
                            best = ampBe;
                        }
                    }
                }
            }
        }
        return best;
    }
}
