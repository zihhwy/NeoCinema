package com.neocinema.block;

import com.mojang.serialization.MapCodec;
import com.neocinema.config.NeoCinemaConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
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
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

public final class CinemaProjectorBlock extends BaseEntityBlock {
    public static final MapCodec<CinemaProjectorBlock> CODEC = simpleCodec(CinemaProjectorBlock::new);
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;
    public static final int MAX_THROW = 64;

    private static final VoxelShape SHAPE = Block.box(2, 0, 2, 14, 16, 14);

    public CinemaProjectorBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected MapCodec<CinemaProjectorBlock> codec() {
        return CODEC;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new CinemaProjectorBlockEntity(pos, state);
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getHorizontalDirection());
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

    public static Vec3 lensPosition(BlockPos pos, Direction facing) {
        return Vec3.atBottomCenterOf(pos).add(facing.getStepX() * (7.0 / 16.0), 7.0 / 16.0,
                facing.getStepZ() * (7.0 / 16.0));
    }

    public static boolean canAimAt(BlockPos pos, Direction facing, CinemaScreenBlockEntity screen) {
        Direction screenFacing = screen.getBlockState().getValue(CinemaScreenBlock.FACING);
        var state = screen.getSnapshot();
        Direction right = screenFacing.getCounterClockWise();
        Vec3 center = Vec3.atBottomCenterOf(screen.getBlockPos())
                .add(screenFacing.getStepX() * 0.46, state.screenHeight() * 0.5, screenFacing.getStepZ() * 0.46);
        if (state.screenWidth() % 2 == 0) {
            center = center.add(right.getStepX() * -0.5, 0.0, right.getStepZ() * -0.5);
        }
        Vec3 toScreen = center.subtract(lensPosition(pos, facing));
        return toScreen.lengthSqr() <= MAX_THROW * MAX_THROW
                && toScreen.dot(Vec3.atLowerCornerOf(facing.getNormal())) > 0.5
                && toScreen.dot(Vec3.atLowerCornerOf(screenFacing.getNormal())) < -0.5;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
                                               Player player, BlockHitResult hit) {
        if (!level.isClientSide) {
            BlockPos screenPos = level.getBlockEntity(pos) instanceof CinemaProjectorBlockEntity projector
                    ? projector.getScreenPos() : null;
            if (screenPos == null) {
                player.displayClientMessage(Component.translatable("message.neocinema.projector.unpaired"), true);
            } else if (level.isLoaded(screenPos)
                    && level.getBlockEntity(screenPos) instanceof CinemaScreenBlockEntity screen) {
                if (canAimAt(pos, state.getValue(FACING), screen)) {
                    return ((CinemaScreenBlock) screen.getBlockState().getBlock())
                            .openConsoleForPlayer(level, screenPos, player);
                }
                player.displayClientMessage(Component.translatable("message.neocinema.projector.aim", MAX_THROW), true);
            } else {
                player.displayClientMessage(Component.translatable("message.neocinema.projector.missing"), true);
            }
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    public static void pair(Level level, BlockPos pos, Player player, @Nullable BlockPos screenPos) {
        if (!player.hasPermissions(NeoCinemaConfig.COMMON.controlPermissionLevel.get())) {
            player.displayClientMessage(Component.translatable("message.neocinema.projector.permission"), true);
        } else if (screenPos == null) {
            player.displayClientMessage(Component.translatable("message.neocinema.projector.unpaired"), true);
        } else if (!level.isLoaded(screenPos)
                || !(level.getBlockEntity(screenPos) instanceof CinemaScreenBlockEntity screen)) {
            player.displayClientMessage(Component.translatable("message.neocinema.projector.missing"), true);
        } else if (level.getBlockEntity(pos) instanceof CinemaProjectorBlockEntity projector) {
            if (canAimAt(pos, projector.getBlockState().getValue(FACING), screen)) {
                projector.bindToScreen(screenPos);
                player.displayClientMessage(Component.translatable("message.neocinema.projector.paired",
                        screenPos.toShortString()), true);
            } else {
                player.displayClientMessage(Component.translatable("message.neocinema.projector.aim", MAX_THROW), true);
            }
        }
    }
}
