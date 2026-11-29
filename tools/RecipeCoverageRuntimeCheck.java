import dev.netlab.*;
import dev.netlab.core.*;
import com.google.gson.*;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.*;
import net.minecraft.core.registries.*;
import net.minecraft.resources.*;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.*;
import java.nio.file.*;
import java.util.*;

/** Actual recipe codecs/matching and survival reachability. No Level or Minecraft process. */
public final class RecipeCoverageRuntimeCheck {
    static int checks;
    static void check(boolean ok,String name){if(!ok)throw new AssertionError(name);checks++;}
    record Entry(String name,Recipe<?> recipe,JsonObject data,ItemStack output,CraftingInput input){}
    static final List<Entry> entries=new ArrayList<>();
    static CraftingInput input(JsonObject data){
        var stacks=new ArrayList<ItemStack>();int width=3,height=3;
        if(data.has("pattern")){var pattern=data.getAsJsonArray("pattern");height=pattern.size();width=pattern.get(0).getAsString().length();
            for(var row:pattern)for(char c:row.getAsString().toCharArray())stacks.add(c==' '?ItemStack.EMPTY:new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(data.getAsJsonObject("key").getAsJsonObject(""+c).get("item").getAsString()))));
        }else{for(var item:data.getAsJsonArray("ingredients"))stacks.add(new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(item.getAsJsonObject().get("item").getAsString()))));while(stacks.size()<9)stacks.add(ItemStack.EMPTY);}
        return CraftingInput.of(width,height,stacks);
    }
    static List<String> ingredients(JsonObject data){var result=new ArrayList<String>();if(data.has("key"))for(var e:data.getAsJsonObject("key").entrySet())result.add(e.getValue().getAsJsonObject().get("item").getAsString());else if(data.has("ingredients"))for(var e:data.getAsJsonArray("ingredients"))result.add(e.getAsJsonObject().getAsJsonPrimitive(e.getAsJsonObject().has("id")?"id":"item").getAsString());else result.add(data.getAsJsonObject("ingredient").get("item").getAsString());return result;}
    public static void main(String[] args)throws Exception{
        SputnikRuntimeCheck.main(args);MediaRuntimeCheck.register();var registries=RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);var ops=RegistryOps.create(JsonOps.INSTANCE,registries);
        List<RecipeHolder<?>> modules=new ArrayList<>();
        for(String addon:List.of("main","automation","mobile","sputnik","media")){String namespace=addon.equals("main")?"netlab":"netlab"+addon;var root=Path.of("src",addon,"resources/data",namespace,"recipe");
            try(var files=Files.list(root)){for(var file:files.filter(f->f.toString().endsWith(".json")).sorted().toList()){
                var data=JsonParser.parseString(Files.readString(file)).getAsJsonObject();var recipe=Recipe.CODEC.parse(ops,data).getOrThrow();var out=recipe.getResultItem(registries);check(!out.isEmpty(),"real recipe result: "+file);check(out.getCount()<=out.getMaxStackSize(),"recipe output fits an actual item stack: "+file);
                for(String ingredient:ingredients(data)){check(BuiltInRegistries.ITEM.containsKey(ResourceLocation.parse(ingredient)),"registered ingredient "+ingredient);check(ingredient.startsWith("minecraft:")||ingredient.startsWith("netlab:")||ingredient.startsWith(namespace+":"),"addon recipe works without other optional addons: "+file);}
                CraftingInput in=null;if(recipe instanceof CraftingRecipe crafting){in=input(data);check(crafting.matches(in,null),"advertised grid matches "+file);var result=crafting.assemble(in,registries);check(result.is(out.getItem())&&result.getCount()==out.getCount(),"exact item and quantity "+file);
                    var missing=new ArrayList<>(in.items());for(int i=0;i<missing.size();i++)if(!missing.get(i).isEmpty()){missing.set(i,ItemStack.EMPTY);break;}check(!crafting.matches(CraftingInput.of(in.width(),in.height(),missing),null),"missing material rejects craft "+file);
                }
                boolean module=out.getItem() instanceof ModuleItem||out.getItem() instanceof dev.netlab.api.PortableModules.ModuleItem||out.is(NetLab.RACK_SUPPLY.get());
                check(module==(recipe instanceof ModuleAssemblyRecipe),"modules use the assembler exclusively: "+file);
                if(recipe instanceof ModuleAssemblyRecipe assembly){
                    if(assembly.inputs().stream().anyMatch(stack->stack.is(NetLab.ADVANCED_BOARD.get()))) {
                        check(assembly.inputs().size()>=4,"advanced module also requires specialized materials: "+file);
                    }
                    String name=file.getFileName().toString().replace(".json","");
                    modules.add(new RecipeHolder<>(ResourceLocation.fromNamespaceAndPath(namespace,name),assembly));
                }
                if(out.getItem() instanceof RoutedCableItem){check(out.getCount()==6,"every cable craft yields exactly six: "+file);if(in!=null){int reused=in.items().stream().filter(x->x.getItem() instanceof RoutedCableItem).mapToInt(ItemStack::getCount).sum();if(reused>0)check(reused==out.getCount(),"cable conversion conserves quantity: "+file);}}
                entries.add(new Entry(file.toString(),recipe,data,out,in));
            }}
        }
        for(var a:entries)if(a.input()!=null)for(var b:entries)if(a!=b&&b.recipe() instanceof CraftingRecipe other&&other.matches(a.input(),null))check(a.output().is(b.output().getItem())&&a.output().getCount()==b.output().getCount(),"unambiguous recipe grid: "+a.name()+" vs "+b.name());
        var available=new HashSet<String>();for(var id:BuiltInRegistries.ITEM.keySet())if(id.getNamespace().equals("minecraft"))available.add(id.toString());available.addAll(List.of("netlab:ciscium_ore","netlab:deepslate_ciscium_ore","netlab:raw_ciscium"));
        int previous;do{previous=available.size();for(var e:entries)if((!(e.recipe() instanceof ModuleAssemblyRecipe)||available.contains("netlab:module_assembler"))&&available.containsAll(ingredients(e.data())))available.add(BuiltInRegistries.ITEM.getKey(e.output().getItem()).toString());
            if(available.containsAll(List.of("netlabmobile:sim_station","netlabmobile:blank_sim")))available.add("netlabmobile:sim_card");
        }while(previous!=available.size());
        int items=0;for(var id:BuiltInRegistries.ITEM.keySet())if(Set.of("netlab","netlabautomation","netlabmobile","netlabsputnik","netlabmedia").contains(id.getNamespace())){
            if(id.toString().equals("netlab:creative_energy_source")||id.toString().equals("netlab:wall_power_cable"))continue;
            check(available.contains(id.toString()),"survival crafting/production chain reaches "+id);items++;
        }
        check(entries.stream().noneMatch(e->BuiltInRegistries.ITEM.getKey(e.output().getItem()).toString().equals("netlab:creative_energy_source")),"intentional creative generator remains without survival recipe");
        check(entries.stream().noneMatch(e->BuiltInRegistries.ITEM.getKey(e.output().getItem()).toString().equals("netlabmobile:sim_card")),"authenticated SIM cannot be forged on a crafting table");
        int cables=0;for(var item:BuiltInRegistries.ITEM)if(item instanceof RoutedCableItem&&!BuiltInRegistries.ITEM.getKey(item).getPath().equals("wall_power_cable")){check(entries.stream().anyMatch(e->e.output().is(item)),"every physical cable has a real crafting recipe: "+BuiltInRegistries.ITEM.getKey(item));cables++;}check(cables==17,"all seventeen physical cable items are covered across addons");
        var manager=new RecipeManager(registries);
        manager.replaceRecipes(modules);
        var assembly=ModuleAssemblyRecipe.sorted(manager);
        check(assembly.size()==modules.size(),"recipe manager exposes all module recipes to the menu and JEI");
        // The stand-alone fixture replaces FML initialization, including vanilla registry sync flags.
        var sync=net.neoforged.neoforge.registries.BaseMappedRegistry.class.getDeclaredMethod("setSync",boolean.class);
        sync.setAccessible(true);
        for(var registry:List.of(BuiltInRegistries.RECIPE_SERIALIZER,BuiltInRegistries.ITEM,BuiltInRegistries.DATA_COMPONENT_TYPE))
            sync.invoke(registry,true);
        for(var holder:assembly){
            var buffer=new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(),registries);
            try{
                RecipeHolder.STREAM_CODEC.encode(buffer,holder);
                var decoded=RecipeHolder.STREAM_CODEC.decode(buffer);
                check(decoded.id().equals(holder.id())&&decoded.value() instanceof ModuleAssemblyRecipe synced
                        &&ItemStack.matches(synced.result(),holder.value().result())
                        &&ItemStack.listMatches(synced.inputs(),holder.value().inputs()),"server synchronizes exact result, ingredients and quantities for "+holder.id());
            }finally{buffer.release();}
        }
        int before=FabricationRuntimeCheck.checks;
        FabricationRuntimeCheck.checkAssemblyMenu(assembly);
        checks+=FabricationRuntimeCheck.checks-before;
        creativeCatalog();
        System.out.println(checks+" recipe checks passed: "+entries.size()+" recipes; "+items+" survival-obtainable items across five mods. No game launched.");
    }
    private static void creativeCatalog()throws Exception{
        var display=NetLab.class.getDeclaredMethod("creativeItems",CreativeModeTab.Output.class);
        display.setAccessible(true);
        var items=new ArrayList<ItemStack>();
        var listed=new HashSet<Item>();
        display.invoke(null,(CreativeModeTab.Output)(stack,visibility)->{
            check(stack.getCount()==1&&listed.add(stack.getItem()),"the unified NetLab tab introduces no duplicate stacks");
            items.add(stack);
        });
        var groups=CreativeSections.sections();
        check(groups.stream().map(CreativeSections.Section::id).collect(java.util.stream.Collectors.toSet())
                .equals(Set.of("equipment","modules","netlabautomation","netlabmedia","netlabmobile","netlabsputnik")),
                "only sections supplied by installed equipment addons appear");
        var modules=CreativeSections.items(CreativeSections.MODULES,items);
        for(var entry:entries){
            var item=entry.output().getItem();
            if(entry.recipe() instanceof ModuleAssemblyRecipe)check(modules.stream().anyMatch(stack->stack.is(item)),"each assembled module appears in Modules");
            check(listed.contains(item),"ordinary recipes remain reachable via the unified creative tab and search: "+entry.name());
        }
        var equipment=CreativeSections.items(CreativeSections.EQUIPMENT,items);
        check(equipment.stream().anyMatch(stack->stack.is(NetLab.PROJECTOR_ITEM.get()))
                &&equipment.stream().noneMatch(stack->stack.getItem() instanceof ModuleItem),"Equipment shows the projector and keeps modules in their section");
        for(var section:groups.subList(2,groups.size())){
            var contents=CreativeSections.items(section.id(),items);
            check(!contents.isEmpty()&&contents.stream().allMatch(stack->
                    BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace().equals(section.id())),
                    "addon subtab contains its own items: "+section.id());
        }
    }
}
