package dev.netlab.client;

import dev.netlab.cyberarena.ArenaMultiCableItem;
import dev.netlab.cyberarena.ArenaMultiCableMenu;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

import java.util.ArrayList;
import java.util.List;

/** Small selector that asks the server to validate every selected cable mode. */
public final class ArenaMultiCableScreen extends AbstractContainerScreen<ArenaMultiCableMenu> {
    private static final int PAGE_SIZE = 10;
    private final List<Button> choices = new ArrayList<>();
    private int page;
    private Button previous;
    private Button next;

    public ArenaMultiCableScreen(ArenaMultiCableMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 250;
        imageHeight = 176;
        titleLabelX = 10;
        titleLabelY = 9;
    }

    @Override protected void init() {
        super.init();
        choices.clear();
        for (int i = 0; i < PAGE_SIZE; i++) {
            final int index = i;
            int x = leftPos + 10 + (i % 2) * 115;
            int y = topPos + 30 + (i / 2) * 23;
            Button button = Button.builder(Component.empty(), b -> minecraft.gameMode.handleInventoryButtonClick(menu.containerId, page * PAGE_SIZE + index))
                    .bounds(x, y, 110, 20).build();
            choices.add(addRenderableWidget(button));
        }
        addRenderableWidget(Button.builder(Component.literal("Готово"), b -> onClose())
                .bounds(leftPos + 88, topPos + 151, 74, 18).build());
        previous = addRenderableWidget(Button.builder(Component.literal("◀"), b -> { page--; refresh(); })
                .bounds(leftPos + 10, topPos + 151, 38, 18).build());
        next = addRenderableWidget(Button.builder(Component.literal("▶"), b -> { page++; refresh(); })
                .bounds(leftPos + 202, topPos + 151, 38, 18).build());
        refresh();
    }

    private Component label(int index) {
        String type = menu.type(index);
        String prefix = type.equals(menu.selectedType(minecraft.player)) ? "✓ " : "";
        return Component.literal(font.plainSubstrByWidth(prefix + ArenaMultiCableItem.typeDescription(type), 101));
    }

    @Override protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        graphics.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, 0xff172832);
        graphics.fill(leftPos + 2, topPos + 2, leftPos + imageWidth - 2, topPos + imageHeight - 2, 0xff263b46);
    }

    @Override protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, title, titleLabelX, titleLabelY, 0xffe6f4f4, false);
    }

    private void refresh() {
        for (int i = 0; i < choices.size(); i++) {
            int index = page * PAGE_SIZE + i;
            Button button = choices.get(i);
            button.visible = index < menu.typeCount();
            if (!button.visible) continue;
            button.active = menu.allowed(index, minecraft.player);
            button.setMessage(label(index));
            button.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(
                    ArenaMultiCableItem.typeDescription(menu.type(index)))));
        }
        previous.active = page > 0;
        next.active = (page + 1) * PAGE_SIZE < menu.typeCount();
    }

    @Override protected void containerTick() { refresh(); }
}
