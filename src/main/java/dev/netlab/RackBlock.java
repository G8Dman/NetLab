package dev.netlab;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/** Both halves keep their own physical bays and cable endpoints. */
public final class RackBlock extends DeviceBlock {
    public static final int SINGLE = 0;
    public static final int LOWER = 1;
    public static final int UPPER = 2;

    public RackBlock(Properties properties) {
        super(properties, "rack", true);
    }

    @Override public BlockState getStateForPlacement(BlockPlaceContext context) {
        var state = super.getStateForPlacement(context);
        var below = context.getLevel().getBlockState(context.getClickedPos().below());
        if (below.is(this) && below.getValue(RACK_PART) == SINGLE) {
            return state.setValue(FACING, below.getValue(FACING)).setValue(RACK_PART, UPPER);
        }
        return state;
    }

    private static Direction connection(BlockState state) {
        return switch (state.getValue(RACK_PART)) {
            case LOWER -> Direction.UP;
            case UPPER -> Direction.DOWN;
            default -> null;
        };
    }

    private boolean matchesFacing(BlockState state, BlockState other) {
        return other.is(this) && other.getValue(FACING) == state.getValue(FACING);
    }

    public static BlockPos partner(BlockGetter level, BlockPos pos, BlockState state) {
        if (!(state.getBlock() instanceof RackBlock rack)) return null;
        Direction direction = connection(state);
        if (direction == null) return null;
        BlockPos target = pos.relative(direction);
        var other = level.getBlockState(target);
        return rack.matchesFacing(state, other) && connection(other) == direction.getOpposite() ? target : null;
    }

    @Override protected BlockState updateShape(BlockState state, Direction side, BlockState neighbor,
                                               LevelAccessor level, BlockPos pos, BlockPos neighborPos) {
        if (side.getAxis() == Direction.Axis.Y) {
            boolean aligned = matchesFacing(state, neighbor);
            var link = connection(state);
            if (state.getValue(RACK_PART) == SINGLE && aligned && connection(neighbor) == side.getOpposite()) {
                return state.setValue(RACK_PART, side == Direction.UP ? LOWER : UPPER);
            }
            if (link == side && (!aligned || connection(neighbor) != side.getOpposite())) {
                return state.setValue(RACK_PART, SINGLE);
            }
        }
        return super.updateShape(state, side, neighbor, level, pos, neighborPos);
    }

    @Override protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moved) {
        super.onPlace(state, level, pos, old, moved);
        // A structure or carried half may arrive with a saved connection but no mate.
        if (!level.isClientSide && !old.is(this) && connection(state) != null) level.scheduleTick(pos, this, 1);
    }

    @Override protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        if (connection(state) != null && partner(level, pos, state) == null) {
            level.setBlock(pos, state.setValue(RACK_PART, SINGLE), Block.UPDATE_ALL);
        }
    }

    @Override protected ItemInteractionResult useItemOn(ItemStack item, BlockState state, Level level, BlockPos pos,
                                                        Player player, InteractionHand hand, BlockHitResult hit) {
        if (item.is(this.asItem())) return ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION;
        return super.useItemOn(item, state, level, pos, player, hand, hit);
    }

    @Override protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
                                                          BlockHitResult hit) {
        if (partner(level, pos, state) == null) return super.useWithoutItem(state, level, pos, player, hit);
        if (player instanceof ServerPlayer server) RackPanel.send(server, pos, true);
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
