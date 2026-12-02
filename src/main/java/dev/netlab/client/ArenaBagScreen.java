package dev.netlab.client;

import dev.netlab.cyberarena.ArenaBagMenu;
import dev.netlab.cyberarena.ArenaEquipmentCategory;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Comparator;

/** Catalog UI; item grants and favorite writes are handled by server menu buttons. */
public final class ArenaBagScreen extends AbstractContainerScreen<ArenaBagMenu> {
    private static final int ROWS = 6;
    private static final int FIRST_ROW = 68;
    private enum View {
        ALL("Все"), FAVORITES("Избранное"), RECENT("Недавнее");
        final String label;
        View(String label) { this.label = label; }
    }
    private final List<Integer> filtered = new ArrayList<>();
    private final List<Button> rows = new ArrayList<>();
    private EditBox search;
    private int scroll;
    private View view = View.ALL;
    private int category = -1;
    private ArenaBagMenu.Preferences preferences;

    public ArenaBagScreen(ArenaBagMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 300;
        imageHeight = 212;
        titleLabelX = 10;
        titleLabelY = 8;
    }

    @Override protected void init() {
        super.init();
        String old = search == null ? "" : search.getValue();
        search = new EditBox(font, leftPos + 10, topPos + 24, 280, 18, Component.literal("Поиск оборудования"));
        search.setMaxLength(64);
        search.setHint(Component.literal("Поиск оборудования…"));
        search.setResponder(value -> { scroll = 0; refreshRows(); });
        search.setValue(old);
        addRenderableWidget(search);
        addRenderableWidget(Button.builder(Component.literal(categoryLabel()), button -> {
            category++;
            if (category == ArenaEquipmentCategory.values().length) category = -1;
            button.setMessage(Component.literal(categoryLabel()));
            scroll = 0;
            refreshRows();
        }).bounds(leftPos + 10, topPos + 45, 154, 18).build());
        addRenderableWidget(Button.builder(Component.literal(view.label), button -> {
            view = View.values()[(view.ordinal() + 1) % View.values().length];
            button.setMessage(Component.literal(view.label));
            scroll = 0;
            refreshRows();
        }).bounds(leftPos + 174, topPos + 45, 116, 18).build());
        rows.clear();
        for (int row = 0; row < ROWS; row++) {
            int visibleRow = row;
            rows.add(addRenderableWidget(Button.builder(Component.empty(), button -> choose(visibleRow))
                    .bounds(leftPos + 34, topPos + FIRST_ROW + row * 20, 256, 18).build()));
        }
        addRenderableWidget(Button.builder(Component.literal("▲"), button -> { scroll = Math.max(0, scroll - ROWS); refreshRows(); })
                .bounds(leftPos + 10, topPos + 191, 40, 16).build());
        addRenderableWidget(Button.builder(Component.literal("▼"), button -> { scroll = Math.min(Math.max(0, filtered.size() - ROWS), scroll + ROWS); refreshRows(); })
                .bounds(leftPos + 54, topPos + 191, 40, 16).build());
        refreshRows();
    }

    private String categoryLabel() {
        return category < 0 ? "Все категории" : ArenaEquipmentCategory.values()[category].label;
    }

    private String itemId(int index) {
        return BuiltInRegistries.ITEM.getKey(menu.displayStack(index).getItem()).toString();
    }

    private void refreshRows() {
        if (search == null) return;
        preferences = menu.preferences();
        filtered.clear();
        String query = search.getValue().toLowerCase(Locale.ROOT);
        for (int i = 0; i < menu.catalogSize(); i++) {
            var stack = menu.displayStack(i);
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            if (category >= 0 && ArenaEquipmentCategory.of(stack.getItem()).ordinal() != category) continue;
            if (view == View.FAVORITES && !preferences.favorites().contains(id)) continue;
            if (view == View.RECENT && !preferences.recent().contains(id)) continue;
            if (stack.getHoverName().getString().toLowerCase(Locale.ROOT).contains(query)
                    || id.contains(query)) filtered.add(i);
        }
        if (view == View.RECENT) filtered.sort(Comparator.comparingInt(index -> preferences.recent().indexOf(itemId(index))));
        scroll = Math.clamp(scroll, 0, Math.max(0, filtered.size() - ROWS));
        for (int row = 0; row < rows.size(); row++) {
            int at = scroll + row;
            Button button = rows.get(row);
            button.visible = at < filtered.size();
            if (button.visible) {
                int index = filtered.get(at);
                var name = menu.displayStack(index).getHoverName();
                button.setMessage(Component.literal((preferences.favorites().contains(itemId(index)) ? "★  " : "☆  ")
                        + font.plainSubstrByWidth(name.getString(), 232)));
                button.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(
                        ArenaEquipmentCategory.of(menu.displayStack(index).getItem()).description + "\nЛКМ — получить. ПКМ — избранное.")));
            }
        }
    }

    private void choose(int row) {
        int at = scroll + row;
        if (at >= filtered.size()) return;
        int index = filtered.get(at);
        minecraft.gameMode.handleInventoryButtonClick(menu.containerId, index);
        refreshRows();
    }

    @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 1) {
            for (int row = 0; row < rows.size(); row++) {
                int at = scroll + row;
                if (at < filtered.size() && rows.get(row).visible && rows.get(row).isMouseOver(mouseX, mouseY)) {
                    minecraft.gameMode.handleInventoryButtonClick(menu.containerId,
                            ArenaBagMenu.FAVORITE_BUTTON_BASE + filtered.get(at));
                    refreshRows();
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        graphics.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, 0xff172832);
        graphics.fill(leftPos + 2, topPos + 2, leftPos + imageWidth - 2, topPos + imageHeight - 2, 0xff263b46);
        for (int row = 0; row < rows.size(); row++) {
            int at = scroll + row;
            if (at >= filtered.size()) continue;
            int y = topPos + FIRST_ROW + 1 + row * 20;
            graphics.renderItem(menu.displayStack(filtered.get(at)), leftPos + 13, y);
        }
    }

    @Override protected void containerTick() {
        if (!menu.preferences().equals(preferences)) refreshRows();
    }

    @Override protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, title, titleLabelX, titleLabelY, 0xffe6f4f4, false);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        renderTooltip(graphics, mouseX, mouseY);
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (x >= leftPos && x <= leftPos + imageWidth && y >= topPos + FIRST_ROW && y < topPos + 188) {
            scroll = Math.clamp(scroll - (int) Math.signum(vertical), 0, Math.max(0, filtered.size() - ROWS));
            refreshRows();
            return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (search.isFocused() && key != 256) {
            if (search.keyPressed(key, scanCode, modifiers)) return true;
            if (minecraft.options.keyInventory.matches(key, scanCode)) return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }
}
