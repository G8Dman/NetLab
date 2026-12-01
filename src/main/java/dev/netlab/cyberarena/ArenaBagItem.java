package dev.netlab.cyberarena;

import net.minecraft.network.chat.Component;
import net.minecraft.world.item.BundleItem;
import net.minecraft.world.item.ItemStack;

public final class ArenaBagItem extends BundleItem {
    public ArenaBagItem(Properties properties) { super(properties); }
    @Override public Component getName(ItemStack stack) { return Component.literal("Соревновательная сумка"); }
}
