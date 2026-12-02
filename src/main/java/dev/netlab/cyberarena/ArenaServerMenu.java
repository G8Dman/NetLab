package dev.netlab.cyberarena;

import dev.netlab.NetLab;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

public final class ArenaServerMenu extends AbstractContainerMenu {
    private final SimpleContainer drive = new SimpleContainer(1);
    private final BlockPos position;
    private final DataSlot phase = DataSlot.standalone();
    private final DataSlot opposingTeamHasFlag = DataSlot.standalone();

    public ArenaServerMenu(int id, Inventory inventory) {
        this(id, inventory, null);
    }

    ArenaServerMenu(int id, Inventory inventory, BlockPos position) {
        super(NetLab.CTF_SERVER_MENU.get(), id);
        this.position = position == null ? null : position.immutable();
        addSlot(new Slot(drive, 0, 80, 53) {
            @Override public boolean mayPlace(ItemStack stack) { return stack.is(NetLab.CTF_FLASH.get()); }
        });
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) addSlot(new Slot(inventory, col + row * 9 + 9, 8 + col * 18, 110 + row * 18));
        }
        for (int col = 0; col < 9; col++) addSlot(new Slot(inventory, col, 8 + col * 18, 168));
        addDataSlot(phase);
        addDataSlot(opposingTeamHasFlag);
        refresh(inventory.player);
    }

    private void refresh(Player player) {
        if (!(player instanceof ServerPlayer serverPlayer)) return;
        var match = ArenaMatchStore.get(serverPlayer.server);
        phase.set(match.state().ordinal());
        opposingTeamHasFlag.set(match.enemyRecordedFlag(match.teamName(player.getUUID())) ? 1 : 0);
    }

    public MatchClock.State displayPhase() { return MatchClock.State.values()[phase.get()]; }
    public boolean flagRecorded() { return opposingTeamHasFlag.get() != 0; }

    @Override
    public void broadcastChanges() {
        var inventory = (Inventory) slots.get(1).container;
        refresh(inventory.player);
        super.broadcastChanges();
    }

    @Override
    public boolean stillValid(Player player) {
        return position == null || player instanceof ServerPlayer serverPlayer
                && ArenaMatchStore.get(serverPlayer.server).canOpenSubmit(serverPlayer, position);
    }

    @Override
    public boolean clickMenuButton(Player player, int action) {
        if (action != 0 || !(player instanceof ServerPlayer serverPlayer) || !stillValid(player)) return false;
        try {
            String result = ArenaMatchStore.get(serverPlayer.server).submit(serverPlayer, position, drive.getItem(0));
            serverPlayer.sendSystemMessage(Component.literal(result));
            return true;
        } catch (IllegalArgumentException error) {
            serverPlayer.sendSystemMessage(Component.literal(error.getMessage()));
            return false;
        }
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        Slot slot = slots.get(index);
        if (!slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        ItemStack copy = stack.copy();
        if (!(index == 0 ? moveItemStackTo(stack, 1, slots.size(), true) : moveItemStackTo(stack, 0, 1, false)))
            return ItemStack.EMPTY;
        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
        else slot.setChanged();
        slot.onTake(player, stack);
        return copy;
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        if (player instanceof ServerPlayer) clearContainer(player, drive);
    }
}
