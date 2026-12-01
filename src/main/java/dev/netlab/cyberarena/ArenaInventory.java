package dev.netlab.cyberarena;

import dev.netlab.NetLab;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.item.ItemStack;

final class ArenaInventory {
    private ArenaInventory() {}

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

    static void giveKit(ServerPlayer player) {
        player.getInventory().clearContent();
        player.getEnderChestInventory().clearContent();
        player.containerMenu.setCarried(ItemStack.EMPTY);
        player.getInventory().add(new ItemStack(NetLab.CTF_BAG.get()));
        player.getInventory().add(new ItemStack(NetLab.CTF_MULTICABLE.get(), 16));
        player.getInventory().add(new ItemStack(NetLab.ROUTER.get()));
        player.getInventory().add(new ItemStack(NetLab.SWITCH.get()));
        player.getInventory().add(new ItemStack(NetLab.PC.get(), 2));
        player.getInventory().add(new ItemStack(NetLab.LAPTOP.get()));
        player.getInventory().add(new ItemStack(NetLab.SCREWDRIVER.get()));
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
    }

    static void restore(ServerPlayer player, CompoundTag saved) {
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
}
