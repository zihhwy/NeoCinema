package com.neocinema.block;

import com.mojang.serialization.MapCodec;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.network.ModNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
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
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Cinema AV Amplifier / DSP Receiver Block (影院AV功放主机).
 * Rack-mount chassis that links to a Cinema Screen and drives Main Towers, Center/Surround speakers, and Subwoofers
 * with real OpenAL EFX crossovers & hall reverb presets.
 */
public class CinemaAmplifierBlock extends BaseEntityBlock {
    public static final MapCodec<CinemaAmplifierBlock> CODEC = simpleCodec(CinemaAmplifierBlock::new);
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;

    private static final VoxelShape SHAPE = Block.box(1.0D, 0.0D, 1.0D, 15.0D, 9.0D, 15.0D);

    public CinemaAmplifierBlock(Properties properties) {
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
        return SHAPE;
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
        return new CinemaAmplifierBlockEntity(pos, state);
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (level instanceof ServerLevel serverLevel && level.getBlockEntity(pos) instanceof CinemaAmplifierBlockEntity ampBe) {
            CinemaScreenBlockEntity nearest = findNearestScreen(serverLevel, pos, 48.0D);
            if (nearest != null) {
                ampBe.linkToScreen(nearest.getBlockPos());
                if (placer instanceof Player p) {
                    p.displayClientMessage(Component.literal(
                            "§a✔ AV功放主机已自动连接银幕 §f[" + nearest.getBlockPos().toShortString()
                                    + "] §7(右键功放打开调音台，放置音箱将自动并入此功放)"),
                            true
                    );
                }
            } else if (placer instanceof Player p) {
                p.displayClientMessage(Component.literal(
                        "§e提示: 请使用【音频调音线钳】将此 AV 功放主机连接至放映幕布"),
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
        if (player instanceof ServerPlayer serverPlayer && level.getBlockEntity(pos) instanceof CinemaAmplifierBlockEntity ampBe) {
            int reqPerm = NeoCinemaConfig.COMMON.controlPermissionLevel.get();
            if (!serverPlayer.hasPermissions(reqPerm)) {
                serverPlayer.displayClientMessage(Component.literal("§c[NeoCinema] 你没有调节影院功放的权限！"), true);
                return InteractionResult.CONSUME;
            }
            BlockPos scrPos = ampBe.getBoundScreenPos();
            PacketDistributor.sendToPlayer(serverPlayer, new ModNetwork.OpenAmplifierGuiPayload(
                    pos,
                    scrPos != null,
                    scrPos == null ? BlockPos.ZERO : scrPos,
                    ampBe.buildProfile(),
                    ampBe.getSpeakers()
            ));
        }
        return InteractionResult.CONSUME;
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        if (!state.is(newState.getBlock())) {
            if (!level.isClientSide && level.getBlockEntity(pos) instanceof CinemaAmplifierBlockEntity ampBe) {
                ampBe.notifyRemoved();
            }
        }
        super.onRemove(state, level, pos, newState, movedByPiston);
    }

    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> tooltipComponents, TooltipFlag tooltipFlag) {
        tooltipComponents.add(Component.literal("§7影院声学系统中枢，提供高低通分频与厅堂混响 DSP"));
        tooltipComponents.add(Component.literal("§8• 右键：打开 AV 功放数字调音台（调节总增益/重低音/人声/混响）"));
        tooltipComponents.add(Component.literal("§8• 配合【落地主音箱】【影院重低音炮】【中置/环绕箱】使用"));
    }

    @Nullable
    static CinemaScreenBlockEntity findNearestScreen(ServerLevel level, BlockPos origin, double maxRadius) {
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
