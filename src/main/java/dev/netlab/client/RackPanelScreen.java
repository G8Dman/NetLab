package dev.netlab.client;

import dev.netlab.FrontPanel;
import dev.netlab.Packets;
import dev.netlab.RackPanel;
import dev.netlab.core.RackLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

public final class RackPanelScreen extends Screen {
    private static final int PANEL_HEIGHT = 212;
    private final BlockPos bottom;
    private final Screen parent;
    private RackPanel.State state;
    private int left, top, panelWidth, ticks;

    private RackPanelScreen(BlockPos bottom, RackPanel.State state, Screen parent) {
        super(Component.literal("Двойной серверный шкаф"));
        this.bottom = bottom;
        this.state = state;
        this.parent = parent;
    }

    public static void receive(Packets.PanelData message) {
        var game = Minecraft.getInstance();
        var state = FrontPanel.GSON.fromJson(message.json(), RackPanel.State.class);
        if (game.screen instanceof RackPanelScreen screen && screen.bottom.equals(message.pos())) {
            if (state.bays().isEmpty()) screen.onClose();
            else if (!screen.state.equals(state)) {
                screen.state = state;
                screen.rebuildWidgets();
            }
        } else if (message.open() && state.bays().size() == 2 * RackLayout.BAY_COUNT) {
            game.setScreen(new RackPanelScreen(message.pos(), state, game.screen));
        }
    }

    @Override protected void init() {
        panelWidth = Math.min(330, width - 24);
        left = (width - panelWidth) / 2;
        top = (height - PANEL_HEIGHT) / 2;
        for (int bay = state.bays().size() - 1; bay >= 0; bay--) {
            int slot = bay;
            var row = state.bays().get(bay);
            String label = row.accessible() ? row.name() : row.installed() ? "Нет доступа" : "Пусто";
            String text = (bay + 1) + "  " + label;
            var button = addRenderableWidget(Button.builder(
                    Component.literal(font.plainSubstrByWidth(text, panelWidth - 22)), pressed -> open(slot))
                    .bounds(left + 8, rowY(bay), panelWidth - 16, 20).build());
            button.active = row.accessible();
        }
        addRenderableWidget(Button.builder(Component.literal("Закрыть"), pressed -> onClose())
                .bounds(left + panelWidth - 86, top + PANEL_HEIGHT - 28, 78, 20).build());
    }

    private void open(int bay) {
        BlockPos host = bottom.above(bay / RackLayout.BAY_COUNT);
        PacketDistributor.sendToServer(new Packets.PanelRequest(host,
                RackLayout.BOTTOM_TO_TOP.get(bay % RackLayout.BAY_COUNT), "open", "", ""));
    }

    private int rowY(int bay) {
        int reverse = state.bays().size() - 1 - bay;
        return top + 27 + reverse * 22 + (reverse / RackLayout.BAY_COUNT) * 13;
    }

    @Override public void tick() {
        if (++ticks % 20 == 0) {
            PacketDistributor.sendToServer(new Packets.PanelRequest(bottom, 0, "rackRefresh", "", ""));
        }
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(0, 0, width, height, 0xe60b141c);
        graphics.fill(left, top, left + panelWidth, top + PANEL_HEIGHT, 0xff182c36);
        graphics.drawString(font, title, left + 8, top + 10, 0xffe2f5f7);
        for (int section = 0; section < state.power().size(); section++) {
            graphics.drawString(font, "Блок питания: " + state.power().get(section), left + 8,
                    rowY(section * RackLayout.BAY_COUNT) + 23, 0xffb9c6bf);
        }
        super.render(graphics, mouseX, mouseY, delta);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void renderBackground(GuiGraphics graphics,int mouseX,int mouseY,float delta) {}
    @Override public void onClose() { minecraft.setScreen(parent); }
}
