package dev.netlab;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;

import java.util.Comparator;
import java.util.List;

/** The menu and JEI read the same recipes from the game's synchronized recipe manager. */
public record ModuleAssemblyRecipe(List<ItemStack> inputs, ItemStack result) implements Recipe<RecipeInput> {
    public static final int INPUT_SLOTS = 5;
    private static final MapCodec<ModuleAssemblyRecipe> CODEC = RecordCodecBuilder.mapCodec(builder -> builder.group(
            Codec.list(ItemStack.STRICT_CODEC, 1, INPUT_SLOTS).fieldOf("ingredients").forGetter(ModuleAssemblyRecipe::inputs),
            ItemStack.STRICT_SINGLE_ITEM_CODEC.fieldOf("result").forGetter(ModuleAssemblyRecipe::result)
    ).apply(builder, ModuleAssemblyRecipe::new));
    private static final StreamCodec<RegistryFriendlyByteBuf, ModuleAssemblyRecipe> STREAM_CODEC = StreamCodec.composite(
            ItemStack.STREAM_CODEC.apply(ByteBufCodecs.list(INPUT_SLOTS)), ModuleAssemblyRecipe::inputs,
            ItemStack.STREAM_CODEC, ModuleAssemblyRecipe::result,
            ModuleAssemblyRecipe::new);

    public static final RecipeSerializer<ModuleAssemblyRecipe> SERIALIZER = new RecipeSerializer<>() {
        @Override public MapCodec<ModuleAssemblyRecipe> codec() { return CODEC; }
        @Override public StreamCodec<RegistryFriendlyByteBuf, ModuleAssemblyRecipe> streamCodec() { return STREAM_CODEC; }
    };

    public ModuleAssemblyRecipe {
        inputs = List.copyOf(inputs);
    }

    public static List<RecipeHolder<ModuleAssemblyRecipe>> sorted(RecipeManager recipes) {
        return recipes.getAllRecipesFor(NetLab.MODULE_ASSEMBLY_TYPE.get()).stream()
                .sorted(Comparator.comparing(RecipeHolder::id))
                .toList();
    }

    @Override public boolean matches(RecipeInput input, Level level) {
        if (input.size() < inputs.size()) return false;
        for (int i = 0; i < inputs.size(); i++) {
            var needed = inputs.get(i);
            var supplied = input.getItem(i);
            if (!supplied.is(needed.getItem()) || supplied.getCount() < needed.getCount()) return false;
        }
        return true;
    }

    @Override public ItemStack assemble(RecipeInput input, HolderLookup.Provider registries) { return result.copy(); }
    @Override public ItemStack getResultItem(HolderLookup.Provider registries) { return result; }
    @Override public boolean canCraftInDimensions(int width, int height) { return width * height >= inputs.size(); }
    @Override public boolean isSpecial() { return true; }
    @Override public RecipeSerializer<?> getSerializer() { return NetLab.MODULE_ASSEMBLY_SERIALIZER.get(); }
    @Override public RecipeType<?> getType() { return NetLab.MODULE_ASSEMBLY_TYPE.get(); }
}
