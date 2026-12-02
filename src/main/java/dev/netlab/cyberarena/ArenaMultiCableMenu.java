package dev.netlab.cyberarena;

import dev.netlab.NetLab;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.List;

/** Type selector only; it has no inventory slots and cannot transfer items. */
public final class ArenaMultiCableMenu extends AbstractContainerMenu {
    private final Inventory inventory;
    private final int hand;
    private final int slot;
    private final ItemStack original;
    private final List<String> modes;

    ArenaMultiCableMenu(int id, Inventory inventory, int hand, List<String> modes) {
        super(NetLab.CTF_MULTICABLE_MENU.get(), id);
        this.inventory = inventory;
        this.hand = hand;
        this.slot = hand == 1 ? inventory.items.size() + inventory.armor.size() : inventory.selected;
        this.original = inventory.getItem(slot);
        this.modes = List.copyOf(modes);
    }

    public ArenaMultiCableMenu(int id, Inventory inventory, FriendlyByteBuf buffer) {
        this(id, inventory, buffer.readVarInt(), readModes(buffer));
    }

    private static List<String> readModes(FriendlyByteBuf buffer) {
        int count = buffer.readVarInt();
        if (count < 0 || count > 32768) throw new IllegalArgumentException("Invalid cable mode count");
        var modes = new ArrayList<String>(count);
        for (int i = 0; i < count; i++) modes.add(buffer.readUtf());
        return modes;
    }

    public int typeCount() { return modes.size(); }
    public String type(int index) {
        return index >= 0 && index < typeCount() ? modes.get(index) : "";
    }
    public String selectedType(Player player) { return held(player).isEmpty() ? "" : ArenaMultiCableItem.type(held(player)); }
    public boolean allowed(int index, Player player) {
        String candidate = type(index);
        if (candidate.isEmpty()) return false;
        if (!(player instanceof ServerPlayer serverPlayer)) return true;
        return ArenaMatchEvents.cableModeAllowed(serverPlayer, candidate);
    }

    @Override public boolean clickMenuButton(Player player, int buttonId) {
        if (!(player instanceof ServerPlayer serverPlayer) || !stillValid(player)
                || buttonId < 0 || buttonId >= typeCount()) return false;
        String selected = type(buttonId);
        if (!ArenaMatchEvents.cableModeAllowed(serverPlayer, selected)) {
            serverPlayer.displayClientMessage(Component.literal("Этот тип кабеля запрещён правилами матча."), true);
            return true;
        }
        ItemStack stack = held(serverPlayer);
        if (stack.isEmpty() || !stack.is(NetLab.CTF_MULTICABLE.get())) return false;
        ArenaMultiCableItem.selectMode(stack, selected);
        inventory.setChanged();
        NetLab.CTF_MULTICABLE.get().clear(serverPlayer.getUUID());
        NetLab.POWER_CABLE.get().clear(serverPlayer.getUUID());
        serverPlayer.connection.send(new net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket(-2, 0, slot, stack.copy()));
        serverPlayer.displayClientMessage(Component.literal("Мультикабель: " + selected), true);
        return true;
    }

    private ItemStack held(Player player) {
        return hand == 0 ? player.getMainHandItem() : hand == 1 ? player.getOffhandItem() : ItemStack.EMPTY;
    }

    @Override public ItemStack quickMoveStack(Player player, int index) { return ItemStack.EMPTY; }
    @Override public boolean stillValid(Player player) {
        if (!(player instanceof ServerPlayer serverPlayer) || hand < 0 || hand > 1) return false;
        if (held(player) != original || !original.is(NetLab.CTF_MULTICABLE.get())
                || (hand == 0 && inventory.selected != slot)) return false;
        var match = ArenaMatchStore.get(serverPlayer.server);
        return match.participant(serverPlayer)
                && (match.state() == MatchClock.State.PREPARATION || match.state() == MatchClock.State.ATTACK);
    }
}
