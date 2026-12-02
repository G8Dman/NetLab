package dev.netlab.cyberarena;

import dev.netlab.DeviceBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class ArenaCentralBlock extends DeviceBlock {
    public static final String KIND = "ctf_central";

    public ArenaCentralBlock(Properties properties) { super(properties, KIND, false); }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return Shapes.block();
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player instanceof ServerPlayer serverPlayer && serverPlayer.hasPermissions(2)) {
            var match = ArenaMatchStore.get(serverPlayer.server);
            serverPlayer.sendSystemMessage(Component.literal(match.centralAt(serverPlayer.serverLevel(), pos)
                    ? match.centralStatus() : "Назначь блок через /netlab ctf server central set"));
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
