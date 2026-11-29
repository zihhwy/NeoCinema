package com.neocinema.block;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Physical collision & interaction panel block automatically placed in empty air cells covered by a 3D cinema screen.
 * Gives the screen real physical presence (blocks walking/projectiles through the screen) and forwards right-clicks
 * anywhere on the screen surface directly to the owning CinemaScreenBlock controller!
 */
public class CinemaScreenPartBlock extends Block {
    public static final MapCodec<CinemaScreenPartBlock> CODEC = simpleCodec(CinemaScreenPartBlock::new);
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;

    // Realistic 6/16-block thick physical screen panel positioned near the front face of the controller plane
    private static final VoxelShape SHAPE_SOUTH = Block.box(0.0D, 0.0D, 10.0D, 16.0D, 16.0D, 16.0D);
    private static final VoxelShape SHAPE_NORTH = Block.box(0.0D, 0.0D, 0.0D, 16.0D, 16.0D, 6.0D);
    private static final VoxelShape SHAPE_EAST = Block.box(10.0D, 0.0D, 0.0D, 16.0D, 16.0D, 16.0D);
    private static final VoxelShape SHAPE_WEST = Block.box(0.0D, 0.0D, 0.0D, 6.0D, 16.0D, 16.0D);

    public CinemaScreenPartBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected MapCodec<? extends Block> codec() {
        return CODEC;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        // Visually rendered as one seamless 3D steel-framed rig by CinemaScreenRenderer
        return RenderShape.INVISIBLE;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return switch (state.getValue(FACING)) {
            case SOUTH -> SHAPE_SOUTH;
            case NORTH -> SHAPE_NORTH;
            case EAST -> SHAPE_EAST;
            case WEST -> SHAPE_WEST;
            default -> SHAPE_NORTH;
        };
    }

    @Override
    protected boolean propagatesSkylightDown(BlockState state, BlockGetter level, BlockPos pos) {
        return true;
    }

    @Override
    protected float getShadeBrightness(BlockState state, BlockGetter level, BlockPos pos) {
        return 1.0F;
    }

    @Override
    public PushReaction getPistonPushReaction(BlockState state) {
        return PushReaction.BLOCK;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hitResult) {
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        BlockPos controllerPos = findOwningController(level, pos, state.getValue(FACING));
        if (controllerPos != null) {
            BlockState controllerState = level.getBlockState(controllerPos);
            if (controllerState.getBlock() instanceof CinemaScreenBlock controllerBlock) {
                return controllerBlock.openConsoleForPlayer(level, controllerPos, player);
            }
        } else {
            // Self-heal if orphaned
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        }
        return InteractionResult.CONSUME;
    }

    @Override
    public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
        if (!level.isClientSide) {
            BlockPos controllerPos = findOwningController(level, pos, state.getValue(FACING));
            if (controllerPos != null && level.getBlockEntity(controllerPos) instanceof CinemaScreenBlockEntity screenBe) {
                // Breaking the screen breaks the controller cleanly (dropping the item in survival)
                screenBe.clearPartBlocks();
                level.destroyBlock(controllerPos, !player.isCreative(), player);
            }
        }
        return super.playerWillDestroy(level, pos, state, player);
    }

    @Override
    protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        if (findOwningController(level, pos, state.getValue(FACING)) == null) {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        }
    }

    @Override
    protected boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
        return true;
    }

    public static BlockPos findOwningController(BlockGetter level, BlockPos partPos, Direction facing) {
        Direction rightDir = facing.getCounterClockWise();
        // Controller sits in the exact same plane (along rightDir and downward up to 36 blocks)
        for (int dy = 0; dy <= 36; dy++) {
            for (int dx = -32; dx <= 32; dx++) {
                BlockPos candidate = partPos.offset(-rightDir.getStepX() * dx, -dy, -rightDir.getStepZ() * dx);
                if (level.getBlockEntity(candidate) instanceof CinemaScreenBlockEntity screenBe) {
                    BlockState bs = screenBe.getBlockState();
                    if (bs.hasProperty(CinemaScreenBlock.FACING) && bs.getValue(CinemaScreenBlock.FACING) == facing) {
                        if (screenBe.coversBlockPos(partPos)) {
                            return candidate;
                        }
                    }
                }
            }
        }
        return null;
    }
}
