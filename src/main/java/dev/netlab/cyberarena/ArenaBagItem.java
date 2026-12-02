package dev.netlab.cyberarena;

import dev.netlab.NetLab;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

public final class ArenaBagItem extends Item {
    public ArenaBagItem(Properties properties) { super(properties); }

    @Override public Component getName(ItemStack stack) {
        return Component.literal("Соревновательная сумка");
    }

    @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack held = player.getItemInHand(hand);
        if (player instanceof ServerPlayer serverPlayer) {
            ArenaMatchStore match = ArenaMatchStore.get(serverPlayer.server);
            if (!match.participant(serverPlayer)
                    || (match.state() != MatchClock.State.PREPARATION && match.state() != MatchClock.State.ATTACK)) {
                serverPlayer.displayClientMessage(Component.literal("Сумка доступна только участникам активного матча."), true);
                return InteractionResultHolder.fail(held);
            }
            int bagSlot = hand == InteractionHand.MAIN_HAND
                    ? serverPlayer.getInventory().selected : serverPlayer.getInventory().items.size() + serverPlayer.getInventory().armor.size();
            var available = catalog().stream().filter(match::equipmentPermitted).toList();
            serverPlayer.openMenu(new SimpleMenuProvider(
                    (id, inventory, ignored) -> new ArenaBagMenu(id, inventory, bagSlot, available),
                    Component.literal("Соревновательная сумка")), buffer -> {
                        buffer.writeVarInt(bagSlot);
                        buffer.writeVarInt(available.size());
                        for (Item item : available) buffer.writeResourceLocation(BuiltInRegistries.ITEM.getKey(item));
                    });
        }
        return InteractionResultHolder.sidedSuccess(held, level.isClientSide);
    }

    static java.util.List<Item> catalog() {
        var all = new java.util.ArrayList<ItemStack>();
        NetLab.creativeItems((stack, visibility) -> all.add(stack));
        return all.stream()
                .map(ItemStack::getItem)
                .filter(item -> {
                    var id = BuiltInRegistries.ITEM.getKey(item);
                    return !id.getNamespace().equals("netlab") || !java.util.Set.of(
                            "cyber_arena_bag", "cyber_arena_wand", "ctf_flash_drive", "ctf_team_server", "ctf_central_server")
                            .contains(id.getPath());
                })
                .distinct()
                .sorted(java.util.Comparator.comparing(item -> BuiltInRegistries.ITEM.getKey(item).toString()))
                .toList();
    }
}
