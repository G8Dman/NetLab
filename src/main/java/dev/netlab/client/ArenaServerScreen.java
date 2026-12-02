package dev.netlab.client;

import dev.netlab.cyberarena.ArenaServerMenu;
import dev.netlab.cyberarena.MatchClock;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

public final class ArenaServerScreen extends AbstractContainerScreen<ArenaServerMenu> {
    private Button submit;

    public ArenaServerScreen(ArenaServerMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageHeight = 192;
        inventoryLabelY = 98;
    }

    @Override
    protected void init() {
        super.init();
        submit = addRenderableWidget(Button.builder(Component.translatable("netlab.ctf.server.submit"),
                button -> minecraft.gameMode.handleInventoryButtonClick(menu.containerId, 0))
                .bounds(leftPos + 28, topPos + 73, 120, 20).build());
    }

    @Override
    protected void containerTick() {
        submit.active = menu.displayPhase() == MatchClock.State.ATTACK && menu.getSlot(0).hasItem();
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        graphics.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, 0xff263b46);
        for (var slot : menu.slots) {
            int x = leftPos + slot.x;
            int y = topPos + slot.y;
            graphics.fill(x - 1, y - 1, x + 17, y + 17, 0xff6d8b93);
            graphics.fill(x, y, x + 16, y + 16, 0xff13212a);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, title, 8, 8, 0xffe6f4f4, false);
        graphics.drawString(font, Component.translatable("netlab.ctf.server.phase", menu.displayPhase().name()), 8, 22, 0xffc7dce2, false);
        graphics.drawString(font, Component.translatable(menu.flagRecorded() ? "netlab.ctf.server.flag.recorded"
                : "netlab.ctf.server.flag.available"), 8, 35, 0xffc7dce2, false);
        graphics.drawString(font, playerInventoryTitle, 8, inventoryLabelY, 0xffe6f4f4, false);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        renderTooltip(graphics, mouseX, mouseY);
    }
}
