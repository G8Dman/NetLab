package dev.netlab.client.compat;

import dev.netlab.ModuleAssemblyRecipe;
import dev.netlab.NetLab;
import dev.netlab.client.CreativeSidebar;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.gui.handlers.IGuiContainerHandler;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.registration.IRecipeCatalystRegistration;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IRecipeRegistration;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.RecipeHolder;

import java.util.List;

@JeiPlugin
public final class ModuleAssemblyJei implements IModPlugin {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(NetLab.ID, "module_assembly");
    private static final RecipeType<RecipeHolder<ModuleAssemblyRecipe>> TYPE = RecipeType.createRecipeHolderType(ID);

    @Override public ResourceLocation getPluginUid() { return ID; }

    @Override public void registerCategories(IRecipeCategoryRegistration registration) {
        registration.addRecipeCategories(new Category(registration.getJeiHelpers().getGuiHelper()));
    }

    @Override public void registerRecipes(IRecipeRegistration registration) {
        var connection = Minecraft.getInstance().getConnection();
        if (connection != null) registration.addRecipes(TYPE, ModuleAssemblyRecipe.sorted(connection.getRecipeManager()));
    }

    @Override public void registerRecipeCatalysts(IRecipeCatalystRegistration registration) {
        registration.addRecipeCatalysts(TYPE, NetLab.MODULE_ASSEMBLER.get().asItem());
    }

    @Override public void registerGuiHandlers(IGuiHandlerRegistration registration) {
        registration.addGuiContainerHandler(CreativeModeInventoryScreen.class,
                new IGuiContainerHandler<CreativeModeInventoryScreen>() {
                    @Override public List<Rect2i> getGuiExtraAreas(CreativeModeInventoryScreen screen) {
                        return screen instanceof CreativeSidebar sidebar ? sidebar.netlab$sidebarAreas() : List.of();
                    }
                });
    }

    private static final class Category implements IRecipeCategory<RecipeHolder<ModuleAssemblyRecipe>> {
        private final IDrawable icon, arrow;

        private Category(IGuiHelper gui) {
            icon = gui.createDrawableItemLike(NetLab.MODULE_ASSEMBLER.get());
            arrow = gui.getRecipeArrow();
        }

        @Override public RecipeType<RecipeHolder<ModuleAssemblyRecipe>> getRecipeType() { return TYPE; }
        @Override public Component getTitle() { return NetLab.MODULE_ASSEMBLER.get().getName(); }
        @Override public int getWidth() { return 155; }
        @Override public int getHeight() { return 32; }
        @Override public IDrawable getIcon() { return icon; }

        @Override public ResourceLocation getRegistryName(RecipeHolder<ModuleAssemblyRecipe> holder) { return holder.id(); }

        @Override public void setRecipe(IRecipeLayoutBuilder layout, RecipeHolder<ModuleAssemblyRecipe> holder, IFocusGroup focuses) {
            var recipe = holder.value();
            for (int i = 0; i < recipe.inputs().size(); i++) {
                layout.addInputSlot(4 + i * 21, 7).setStandardSlotBackground().addItemStack(recipe.inputs().get(i));
            }
            layout.addOutputSlot(134, 7).setOutputSlotBackground().addItemStack(recipe.result());
        }

        @Override public void draw(RecipeHolder<ModuleAssemblyRecipe> recipe, IRecipeSlotsView slots,
                                   GuiGraphics graphics, double mouseX, double mouseY) {
            arrow.draw(graphics, 108, 7);
        }
    }
}
