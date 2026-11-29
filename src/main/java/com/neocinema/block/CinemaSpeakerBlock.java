package com.neocinema.block;

import com.mojang.serialization.MapCodec;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.sync.SpeakerChannel;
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
 * 3D Cinema Surround Speaker Block.
 * - Auto-pairs to the nearest CinemaScreenBlockEntity within 64 blocks when placed, automatically selecting
 *   Left / Right / Surround channel based on its position relative to the screen!
 * - Right-click with empty hand to cycle channel: Left (L) -> Right (R) -> Surround (M).
 * - Right-click with a paired Cinema Remote to re-bind to a specific screen.
 */
public class CinemaSpeakerBlock extends BaseEntityBlock {
    public static final MapCodec<CinemaSpeakerBlock> CODEC = simpleCodec(CinemaSpeakerBlock::new);
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;

    private static final VoxelShape SHAPE_NORTH = Block.box(2.0D, 0.0D, 3.0D, 14.0D, 16.0D, 16.0D);
    private static final VoxelShape SHAPE_SOUTH = Block.box(2.0D, 0.0D, 0.0D, 14.0D, 16.0D, 13.0D);
    private static final VoxelShape SHAPE_WEST = Block.box(3.0D, 0.0D, 2.0D, 16.0D, 16.0D, 14.0D);
    private static final VoxelShape SHAPE_EAST = Block.box(0.0D, 0.0D, 2.0D, 13.0D, 16.0D, 14.0D);

    public CinemaSpeakerBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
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
        return switch (state.getValue(FACING)) {
            case SOUTH -> SHAPE_SOUTH;
            case WEST -> SHAPE_WEST;
            case EAST -> SHAPE_EAST;
            default -> SHAPE_NORTH;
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
            CinemaScreenBlockEntity nearest = findNearestScreen(serverLevel, pos, 64.0D);
            if (nearest != null) {
                SpeakerChannel autoChannel = inferChannelForPosition(nearest, pos);
                speakerBe.bindToScreen(nearest.getBlockPos(), autoChannel);
                if (placer instanceof Player p) {
                    p.displayClientMessage(Component.literal(
                            "§a✔ 音响已接入幕布 §f[" + nearest.getBlockPos().toShortString() + "] §7· 声道: "
                                    + autoChannel.coloredLabel() + " §8(右键切换)"),
                            true
                    );
                }
            } else if (placer instanceof Player p) {
                p.displayClientMessage(Component.literal(
                        "§e提示: 附近未找到幕布，可手持已配对的【放映遥控器】右键此音响完成绑定"),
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
            player.displayClientMessage(Component.literal("§c[NeoCinema] 你没有调整影院音响的权限！"), true);
            return InteractionResult.CONSUME;
        }
        if (level.getBlockEntity(pos) instanceof CinemaSpeakerBlockEntity speakerBe) {
            if (speakerBe.getBoundScreenPos() == null && level instanceof ServerLevel serverLevel) {
                CinemaScreenBlockEntity nearest = findNearestScreen(serverLevel, pos, 64.0D);
                if (nearest != null) {
                    SpeakerChannel auto = inferChannelForPosition(nearest, pos);
                    speakerBe.bindToScreen(nearest.getBlockPos(), auto);
                    level.playSound(null, pos, SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.BLOCKS, 0.6F, 1.2F);
                    player.displayClientMessage(Component.literal(
                            "§a✔ 音响已自动绑定幕布 §f[" + nearest.getBlockPos().toShortString() + "] §7· 声道: "
                                    + auto.coloredLabel()),
                            true
                    );
                    return InteractionResult.CONSUME;
                }
            }
            SpeakerChannel next = speakerBe.cycleChannel();
            level.playSound(null, pos, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.BLOCKS, 0.6F, 1.25F);
            String boundInfo = speakerBe.getBoundScreenPos() != null
                    ? (" §7[幕布 " + speakerBe.getBoundScreenPos().toShortString() + "]")
                    : " §e[未绑定幕布]";
            player.displayClientMessage(Component.literal("🔊 音响声道已切换为: " + next.coloredLabel() + boundInfo), true);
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
        tooltipComponents.add(Component.literal("§7放置在影院内自动接入附近放映幕布，构建 3D 立体声场"));
        tooltipComponents.add(Component.literal("§8• 空手右键：切换 左声道(L) / 右声道(R) / 环绕混合(M)"));
        tooltipComponents.add(Component.literal("§8• 手持已配对遥控器右键：指定绑定到对应幕布"));
        tooltipComponents.add(Component.literal("§8• 支持墙体与羊毛吸音棉真实隔音"));
    }

    public static SpeakerChannel inferChannelForPosition(CinemaScreenBlockEntity screenBe, BlockPos speakerPos) {
        BlockState bs = screenBe.getBlockState();
        if (!bs.hasProperty(CinemaScreenBlock.FACING)) {
            return SpeakerChannel.SURROUND;
        }
        Direction facing = bs.getValue(CinemaScreenBlock.FACING);
        // Audience faces AGAINST screen's outward facing: when standing in audience looking at screen,
        // audience's RIGHT is facing.getCounterClockWise(), audience's LEFT is facing.getClockWise()!
        Direction audienceRight = facing.getCounterClockWise();
        int dx = speakerPos.getX() - screenBe.getBlockPos().getX();
        int dz = speakerPos.getZ() - screenBe.getBlockPos().getZ();
        int projAudienceRight = dx * audienceRight.getStepX() + dz * audienceRight.getStepZ();
        if (projAudienceRight <= -2) {
            return SpeakerChannel.LEFT;
        }
        if (projAudienceRight >= 2) {
            return SpeakerChannel.RIGHT;
        }
        return SpeakerChannel.SURROUND;
    }

    @Nullable
    private static CinemaScreenBlockEntity findNearestScreen(ServerLevel level, BlockPos origin, double maxRadius) {
        int cx0 = origin.getX() >> 4;
        int cz0 = origin.getZ() >> 4;
        int chunkRadius = ((int) Math.ceil(maxRadius)) >> 4;
        CinemaScreenBlockEntity best = null;
        double bestDistSq = maxRadius * maxRadius;

        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                int cx = cx0 + dx;
                int cz = cz0 + dz;
                if (!level.hasChunk(cx, cz)) continue;
                LevelChunk chunk = level.getChunk(cx, cz);
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (be instanceof CinemaScreenBlockEntity screenBe) {
                        double dSq = be.getBlockPos().distSqr(origin);
                        if (dSq < bestDistSq) {
                            bestDistSq = dSq;
                            best = screenBe;
                        }
                    }
                }
            }
        }
        return best;
    }
}
