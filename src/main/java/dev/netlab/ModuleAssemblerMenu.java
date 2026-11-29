package dev.netlab;

import net.minecraft.world.*;
import net.minecraft.world.entity.player.*;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeInput;

import java.util.List;

public final class ModuleAssemblerMenu extends AbstractContainerMenu {
    public static final int RESULT_SLOT = ModuleAssemblyRecipe.INPUT_SLOTS;
    private static final int INVENTORY_START = RESULT_SLOT + 1;
    private static final int HOTBAR_START = INVENTORY_START + 27;
    private static final int INVENTORY_END = HOTBAR_START + 9;

    private final ContainerLevelAccess access;
    private final List<RecipeHolder<ModuleAssemblyRecipe>> recipes;
    private final DataSlot selected = DataSlot.standalone();
    private final Container output = new SimpleContainer(1);
    private final Container inputs = new SimpleContainer(RESULT_SLOT) {
        @Override public void setChanged() {
            super.setChanged();
            ModuleAssemblerMenu.this.slotsChanged(this);
        }
    };
    private final RecipeInput input = new RecipeInput() {
        @Override public ItemStack getItem(int index) { return inputs.getItem(index); }
        @Override public int size() { return inputs.getContainerSize(); }
    };
    private boolean consuming;

    public ModuleAssemblerMenu(int id, Inventory inventory) {
        this(id, inventory, ContainerLevelAccess.NULL);
    }

    public ModuleAssemblerMenu(int id, Inventory inventory, ContainerLevelAccess access) {
        this(id, inventory, access, ModuleAssemblyRecipe.sorted(inventory.player.level().getRecipeManager()));
    }

    public ModuleAssemblerMenu(int id, Inventory inventory, ContainerLevelAccess access,
                               List<RecipeHolder<ModuleAssemblyRecipe>> recipes) {
        super(NetLab.MODULE_ASSEMBLER_MENU.get(), id);
        this.access = access;
        this.recipes = List.copyOf(recipes);
        addDataSlot(selected);
        for (int i = 0; i < RESULT_SLOT; i++) {
            final int index = i;
            addSlot(new Slot(inputs, i, 188 + i * 30, 45) {
                @Override public boolean mayPlace(ItemStack stack) { return accepts(index, stack); }
            });
        }
        addSlot(new Slot(output, 0, 251, 93) {
            @Override public boolean mayPlace(ItemStack stack) { return false; }
            @Override public boolean mayPickup(Player player) { return canCraft(); }
            @Override public void onTake(Player player, ItemStack stack) {
                if (!stack.isEmpty() && consume() && player instanceof net.minecraft.server.level.ServerPlayer serverPlayer) {
                    dev.netlab.api.LearningEvents.emit(serverPlayer, "module.craft", null, 0);
                }
                super.onTake(player, stack);
            }
        });
        for (int row = 0; row < 3; row++)
            for (int col = 0; col < 9; col++)
                addSlot(new Slot(inventory, col + row * 9 + 9, 180 + col * 18, 151 + row * 18));
        for (int col = 0; col < 9; col++) addSlot(new Slot(inventory, col, 180 + col * 18, 209));
    }

    public List<RecipeHolder<ModuleAssemblyRecipe>> recipes() { return recipes; }
    public int selection() { return selected.get(); }
    public ModuleAssemblyRecipe recipe() {
        int index = selection();
        return index >= 0 && index < recipes.size() ? recipes.get(index).value() : null;
    }

    private boolean accepts(int slot, ItemStack stack) {
        var recipe = recipe();
        return recipe != null && slot < recipe.inputs().size() && stack.is(recipe.inputs().get(slot).getItem());
    }

    public boolean canCraft() {
        var recipe = recipe();
        return recipe != null && recipe.matches(input, null);
    }

    @Override public void slotsChanged(Container container) {
        if (consuming) return;
        output.setItem(0, canCraft() ? recipe().result().copy() : ItemStack.EMPTY);
        broadcastChanges();
    }

    @Override public boolean clickMenuButton(Player player, int index) {
        if (index < 0 || index >= recipes.size() || !stillValid(player)) return false;
        selected.set(index);
        slotsChanged(inputs);
        return true;
    }

    private boolean consume() {
        if (!canCraft()) return false;
        var materials = recipe().inputs();
        consuming = true;
        try {
            for (int i = 0; i < materials.size(); i++) inputs.removeItem(i, materials.get(i).getCount());
        } finally {
            consuming = false;
        }
        slotsChanged(inputs);
        return true;
    }

    @Override public boolean stillValid(Player player) {
        return stillValid(access, player, NetLab.MODULE_ASSEMBLER.get());
    }

    @Override public void removed(Player player) {
        super.removed(player);
        access.execute((level, pos) -> clearContainer(player, inputs));
        output.clearContent();
    }

    @Override public ItemStack quickMoveStack(Player player, int index) {
        if (index < 0 || index >= slots.size()) return ItemStack.EMPTY;
        var slot = slots.get(index);
        if (!slot.hasItem()) return ItemStack.EMPTY;
        var stack = slot.getItem();
        var copy = stack.copy();
        if (index == RESULT_SLOT) {
            if (!canCraft() || !moveItemStackTo(stack, INVENTORY_START, INVENTORY_END, true)) return ItemStack.EMPTY;
            slot.onTake(player, copy);
            return copy;
        }
        if (index < RESULT_SLOT) {
            if (!moveItemStackTo(stack, INVENTORY_START, INVENTORY_END, false)) return ItemStack.EMPTY;
        } else {
            boolean moved = false;
            for (int i = 0; i < RESULT_SLOT && !stack.isEmpty(); i++) {
                if (accepts(i, stack)) moved |= moveItemStackTo(stack, i, i + 1, false);
            }
            if (!moved) {
                int start = index < HOTBAR_START ? HOTBAR_START : INVENTORY_START;
                int end = index < HOTBAR_START ? INVENTORY_END : HOTBAR_START;
                if (!moveItemStackTo(stack, start, end, false)) return ItemStack.EMPTY;
            }
        }
        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
        else slot.setChanged();
        if (stack.getCount() == copy.getCount()) return ItemStack.EMPTY;
        slot.onTake(player, stack);
        return copy;
    }
}
