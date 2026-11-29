package dev.netlab.mixin;

import dev.netlab.CreativeSections;
import dev.netlab.NetLab;
import dev.netlab.client.CreativeSidebar;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Mixin(CreativeModeInventoryScreen.class)
public abstract class CreativeInventoryMixin extends AbstractContainerScreen<CreativeModeInventoryScreen.ItemPickerMenu>
        implements CreativeSidebar {
    @Shadow private static CreativeModeTab selectedTab;
    @Shadow private float scrollOffs;
    @Shadow private boolean hasClickedOutside;

    @Unique private final Map<String, Button> netlab$sections = new LinkedHashMap<>();
    @Unique private String netlab$currentSection = CreativeSections.EQUIPMENT;
    @Unique private Rect2i netlab$sidebar;

    protected CreativeInventoryMixin(CreativeModeInventoryScreen.ItemPickerMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void netlab$addSections(CallbackInfo callback) {
        netlab$sections.clear();
        int buttonWidth = Math.max(1, Math.min(86, leftPos - 7));
        int x = leftPos - buttonWidth - 4;
        int y = topPos + 2;
        for (var section : CreativeSections.sections()) {
            var label = Component.literal(font.plainSubstrByWidth(section.title().getString(), Math.max(0, buttonWidth - 8)));
            var button = addRenderableWidget(Button.builder(label, pressed -> netlab$selectSection(section.id()))
                    .bounds(x, y, buttonWidth, 19).tooltip(Tooltip.create(section.title())).build());
            netlab$sections.put(section.id(), button);
            y += 21;
        }
        netlab$sidebar = new Rect2i(x, topPos + 2, buttonWidth, y - topPos - 4);
        netlab$updateButtons();
    }

    @Inject(method = "selectTab", at = @At("TAIL"))
    private void netlab$afterTabChange(CreativeModeTab tab, CallbackInfo callback) {
        netlab$loadSection();
        netlab$updateButtons();
    }

    @Inject(method = "refreshCurrentTabContents", at = @At("TAIL"))
    private void netlab$afterItemsReload(Collection<ItemStack> items, CallbackInfo callback) {
        netlab$loadSection();
    }

    @Inject(method = "hasClickedOutside", at = @At("RETURN"), cancellable = true)
    private void netlab$ignoreOutsideClickOnSidebar(double mouseX, double mouseY, int left, int top, int button,
                                                     CallbackInfoReturnable<Boolean> callback) {
        if (netlab$visible() && netlab$sidebar != null && netlab$sidebar.contains((int) mouseX, (int) mouseY)) {
            hasClickedOutside = false;
            callback.setReturnValue(false);
        }
    }

    @Unique private static boolean netlab$visible() {
        return NetLab.EQUIPMENT_TAB.location().equals(BuiltInRegistries.CREATIVE_MODE_TAB.getKey(selectedTab));
    }

    @Unique private void netlab$selectSection(String section) {
        netlab$currentSection = section;
        netlab$loadSection();
        netlab$updateButtons();
    }

    @Unique private void netlab$loadSection() {
        if (!netlab$visible()) return;
        menu.items.clear();
        menu.items.addAll(CreativeSections.items(netlab$currentSection, selectedTab.getDisplayItems()));
        scrollOffs = 0;
        menu.scrollTo(0);
    }

    @Unique private void netlab$updateButtons() {
        boolean visible = netlab$visible();
        netlab$sections.forEach((id, button) -> {
            button.visible = visible;
            button.active = visible && !id.equals(netlab$currentSection);
        });
    }

    @Override public List<Rect2i> netlab$sidebarAreas() {
        return netlab$visible() && netlab$sidebar != null ? List.of(netlab$sidebar) : List.of();
    }
}
