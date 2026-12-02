package dev.netlab.cyberarena;

import dev.netlab.NetLab;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

final class ArenaInventory {
    private static final String MATCH_KIT = "netlabArenaKit";

    private ArenaInventory() {}

    static boolean hasMatchKit(ServerPlayer player, String match) {
        return player.getPersistentData().getString(MATCH_KIT).equals(match);
    }

    static void markMatch(ServerPlayer player, String match) {
        if (match.isEmpty()) player.getPersistentData().remove(MATCH_KIT);
        else player.getPersistentData().putString(MATCH_KIT, match);
    }

    static CompoundTag capture(ServerPlayer player) {
        var tag = new CompoundTag();
        tag.put("inventory", player.getInventory().save(new ListTag()));
        var ender = new CompoundTag();
        ContainerHelper.saveAllItems(ender, player.getEnderChestInventory().getItems(), player.registryAccess());
        tag.put("ender", ender);
        tag.put("cursor", player.containerMenu.getCarried().saveOptional(player.registryAccess()));
        tag.putInt("level", player.experienceLevel);
        tag.putFloat("progress", player.experienceProgress);
        tag.putInt("totalExperience", player.totalExperience);
        return tag;
    }

    static void giveKit(ServerPlayer player, java.util.function.Predicate<Item> permitted) {
        player.closeContainer();
        player.getInventory().clearContent();
        player.getEnderChestInventory().clearContent();
        player.containerMenu.setCarried(ItemStack.EMPTY);
        player.getInventory().add(new ItemStack(NetLab.CTF_BAG.get()));
        player.getInventory().add(new ItemStack(NetLab.CTF_MULTICABLE.get()));
        for (var item : java.util.List.of(NetLab.ROUTER.get().asItem(), NetLab.SWITCH.get().asItem(),
                NetLab.PC.get().asItem(), NetLab.LAPTOP.get().asItem(), NetLab.SCREWDRIVER.get())) {
            if (permitted.test(item)) player.getInventory().add(new ItemStack(item));
        }
        for (int drive = 0; drive < 3; drive++) player.getInventory().add(new ItemStack(NetLab.CTF_FLASH.get()));
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
    }

    static void restore(ServerPlayer player, CompoundTag saved) {
        player.closeContainer();
        player.getInventory().clearContent();
        player.getEnderChestInventory().clearContent();
        player.containerMenu.setCarried(ItemStack.EMPTY);
        player.getInventory().load(saved.getList("inventory", Tag.TAG_COMPOUND));
        ContainerHelper.loadAllItems(saved.getCompound("ender"), player.getEnderChestInventory().getItems(), player.registryAccess());
        player.containerMenu.setCarried(ItemStack.parseOptional(player.registryAccess(), saved.getCompound("cursor")));
        player.experienceLevel = saved.getInt("level");
        player.experienceProgress = saved.getFloat("progress");
        player.totalExperience = saved.getInt("totalExperience");
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
    }

    static void keepBasicEquipment(ArenaMatchStore match, ServerPlayer player, Item item, net.minecraft.core.BlockPos placed) {
        if (player.isCreative()) return;
        var inventory = player.getInventory();
        int selected = inventory.selected;
        int offhand = inventory.items.size() + inventory.armor.size();
        var fresh = new ItemStack(item);
        int slot = ItemStack.isSameItemSameComponents(inventory.getItem(selected), fresh) ? selected
                : ItemStack.isSameItemSameComponents(inventory.getItem(offhand), fresh) ? offhand : -1;
        if (slot < 0) return;
        int before = inventory.getItem(slot).getCount();
        String id = match.matchId();
        var level = player.serverLevel();
        dev.netlab.Simulation.after(level, dev.netlab.Simulation.now(level) + 50_000_000L, () -> {
            if (!match.matchId().equals(id) || !match.canBuild(player, level, placed)
                    || player.server.getPlayerList().getPlayer(player.getUUID()) != player
                    || level.getBlockState(placed).getBlock().asItem() != item) return false;
            var stack = inventory.getItem(slot);
            if (stack.isEmpty() && before == 1) inventory.setItem(slot, fresh);
            else if (stack.getCount() == before - 1 && ItemStack.isSameItemSameComponents(stack, fresh)) stack.grow(1);
            else return false;
            inventory.setChanged();
            player.inventoryMenu.broadcastChanges();
            return true;
        });
    }
}
