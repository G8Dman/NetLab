package dev.netlab.cyberarena;

import dev.netlab.NetLab;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Server-authoritative catalog. The menu contains no transferable item slots. */
public final class ArenaBagMenu extends AbstractContainerMenu {
    public static final int FAVORITE_BUTTON_BASE = 1 << 20;
    private static final String FAVORITES = "arenaBagFavorites";
    private static final String RECENT = "arenaBagRecent";
    private static final int RECENT_LIMIT = 12;
    private final Inventory inventory;
    private final int bagSlot;
    private final List<Item> catalog;

    ArenaBagMenu(int containerId, Inventory inventory, int bagSlot, List<Item> catalog) {
        super(NetLab.CTF_BAG_MENU.get(), containerId);
        this.inventory = inventory;
        this.bagSlot = bagSlot;
        this.catalog = List.copyOf(catalog);
    }

    /** Network constructor; the same index is checked again on every server action. */
    public ArenaBagMenu(int containerId, Inventory inventory, FriendlyByteBuf buffer) {
        this(containerId, inventory, buffer.readVarInt(), readCatalog(buffer));
    }

    private static List<Item> readCatalog(FriendlyByteBuf buffer) {
        int count = buffer.readVarInt();
        if (count < 0 || count > 32768) throw new IllegalArgumentException("Invalid equipment catalog size");
        var result = new ArrayList<Item>(count);
        for (int i = 0; i < count; i++) result.add(BuiltInRegistries.ITEM.get(buffer.readResourceLocation()));
        return result;
    }

    public int catalogSize() { return catalog.size(); }
    public ItemStack displayStack(int index) {
        if (index < 0 || index >= catalog.size()) return ItemStack.EMPTY;
        return new ItemStack(catalog.get(index));
    }
    public record Preferences(Set<String> favorites, List<String> recent) {}

    public Preferences preferences() {
        var data = bagStack().getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        return new Preferences(Set.copyOf(entries(data, FAVORITES, 256)), List.copyOf(entries(data, RECENT, RECENT_LIMIT)));
    }

    @Override public boolean clickMenuButton(Player player, int buttonId) {
        if (!(player instanceof ServerPlayer serverPlayer) || !authorized(serverPlayer)) return false;
        boolean toggleFavorite = buttonId >= FAVORITE_BUTTON_BASE;
        int index = toggleFavorite ? buttonId - FAVORITE_BUTTON_BASE : buttonId;
        if (index < 0 || index >= catalog.size()) return false;
        Item item = catalog.get(index);
        if (!ArenaMatchStore.get(serverPlayer.server).equipmentPermitted(item)) return false;
        String id = BuiltInRegistries.ITEM.getKey(item).toString();
        if (toggleFavorite) {
            var data = bagStack().getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
            var favorites = entries(data, FAVORITES, 256);
            if (!favorites.remove(id)) favorites.add(id);
            saveEntries(FAVORITES, favorites, 256);
            syncSlot(serverPlayer, bagSlot);
            return true;
        }
        ItemStack fresh = new ItemStack(item);
        if (hasItemType(serverPlayer, item)) {
            serverPlayer.displayClientMessage(Component.literal("У вас уже есть этот тип предмета."), true);
        } else {
            int slot = inventory.getFreeSlot();
            if (slot < 0) {
                serverPlayer.displayClientMessage(Component.literal("В инвентаре нет свободного места."), true);
                return true;
            }
            inventory.setItem(slot, fresh);
            var data = bagStack().getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
            var recent = entries(data, RECENT, RECENT_LIMIT);
            recent.remove(id);
            recent.addFirst(id);
            saveEntries(RECENT, recent, RECENT_LIMIT);
            inventory.setChanged();
            syncSlot(serverPlayer, slot);
            syncSlot(serverPlayer, bagSlot);
        }
        return true;
    }

    private void syncSlot(ServerPlayer player, int slot) {
        player.connection.send(new net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket(
                -2, 0, slot, inventory.getItem(slot).copy()));
    }

    @Override public ItemStack quickMoveStack(Player player, int index) { return ItemStack.EMPTY; }

    private boolean authorized(ServerPlayer player) {
        ItemStack bag = bagStack();
        if (bag.isEmpty() || !bag.is(NetLab.CTF_BAG.get())) return false;
        ArenaMatchStore match = ArenaMatchStore.get(player.server);
        return match.participant(player)
                && (match.state() == MatchClock.State.PREPARATION || match.state() == MatchClock.State.ATTACK);
    }

    private ItemStack bagStack() {
        if (bagSlot < 0 || bagSlot >= inventory.getContainerSize()) return ItemStack.EMPTY;
        return inventory.getItem(bagSlot);
    }

    private static List<String> entries(net.minecraft.nbt.CompoundTag data, String key, int limit) {
        var result = new ArrayList<String>();
        ListTag values = data.getList(key, net.minecraft.nbt.Tag.TAG_STRING);
        for (int i = 0; i < Math.min(values.size(), limit); i++) {
            String id = values.getString(i);
            if (net.minecraft.resources.ResourceLocation.tryParse(id) != null && !result.contains(id)) result.add(id);
        }
        return result;
    }

    private void saveEntries(String key, List<String> entries, int limit) {
        ItemStack bag = bagStack();
        var data = bag.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        var values = new ListTag();
        entries.stream().limit(limit).forEach(id -> values.add(StringTag.valueOf(id)));
        data.put(key, values);
        bag.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        inventory.setChanged();
    }

    private static boolean hasItemType(ServerPlayer player, Item target) {
        Inventory inv = player.getInventory();
        for (ItemStack stack : inv.items) if (!stack.isEmpty() && stack.is(target)) return true;
        for (ItemStack stack : inv.armor) if (!stack.isEmpty() && stack.is(target)) return true;
        for (ItemStack stack : inv.offhand) if (!stack.isEmpty() && stack.is(target)) return true;
        ItemStack cursor = player.containerMenu.getCarried();
        return !cursor.isEmpty() && cursor.is(target);
    }

    @Override public boolean stillValid(Player player) {
        return player instanceof ServerPlayer serverPlayer && authorized(serverPlayer);
    }
}
