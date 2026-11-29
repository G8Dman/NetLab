package dev.netlab;

import dev.netlab.api.PortableModules;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.function.Consumer;

/** One creative tab collects Equipment and Modules plus the equipment from each installed addon. */
public final class CreativeSections {
    public static final String EQUIPMENT = "equipment";
    public static final String MODULES = "modules";
    public record Section(String id, Component title) {}
    private record Addon(Section section, Consumer<CreativeModeTab.Output> items) {}

    private static final ConcurrentSkipListMap<String, Addon> ADDONS = new ConcurrentSkipListMap<>();

    public static void registerAddon(String namespace, String title, Consumer<CreativeModeTab.Output> items) {
        ADDONS.put(namespace, new Addon(new Section(namespace, Component.literal(title)), items));
    }

    public static void addAddonItems(CreativeModeTab.Output output) {
        ADDONS.values().forEach(addon -> addon.items().accept(output));
    }

    public static List<Section> sections() {
        var sections = new ArrayList<Section>();
        sections.add(new Section(EQUIPMENT, Component.translatable("itemGroup.netlab.section.equipment")));
        sections.add(new Section(MODULES, Component.translatable("itemGroup.netlab.section.modules")));
        ADDONS.values().forEach(addon -> sections.add(addon.section()));
        return List.copyOf(sections);
    }

    public static List<ItemStack> items(String section, Collection<ItemStack> stacks) {
        return stacks.stream().filter(stack -> belongs(section, stack)).toList();
    }

    private static boolean belongs(String section, ItemStack stack) {
        var item = stack.getItem();
        boolean module = item instanceof ModuleItem || item instanceof PortableModules.ModuleItem
                || item instanceof RackSupplyItem;
        String namespace = BuiltInRegistries.ITEM.getKey(item).getNamespace();
        return switch (section) {
            case EQUIPMENT -> !module && !ADDONS.containsKey(namespace);
            case MODULES -> module;
            default -> section.equals(namespace);
        };
    }

    private CreativeSections() {}
}
