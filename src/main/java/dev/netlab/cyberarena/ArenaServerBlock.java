package dev.netlab.cyberarena;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

public final class ArenaServerBlock extends Block {
    public ArenaServerBlock(Properties properties) { super(properties); }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player instanceof ServerPlayer serverPlayer) {
            var match = ArenaMatchStore.get(serverPlayer.server);
            if (match.canOpenSubmit(serverPlayer, pos)) {
                String team = match.teamName(player.getUUID());
                serverPlayer.openMenu(new SimpleMenuProvider(
                        (id, inventory, ignored) -> new ArenaServerMenu(id, inventory, pos),
                        Component.translatable("netlab.ctf.server.title", team)));
            } else {
                serverPlayer.displayClientMessage(Component.translatable("netlab.ctf.server.denied"), true);
            }
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
