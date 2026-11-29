import dev.netlab.*;
import dev.netlab.core.*;
import net.minecraft.core.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.*;
import net.minecraft.resources.*;
import net.minecraft.world.item.*;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.block.state.BlockBehaviour;
import java.util.*;

/** Material transactions and actual saved peer NBT; never creates a level, player or game process. */
public final class CableInventoryRuntimeCheck {
    static int checks;
    static void check(boolean value,String name){if(!value)throw new AssertionError(name);checks++;}
    static final class Host extends DeviceEntity {
        Host(BlockPos pos,DeviceBlock block){this(pos,block.defaultBlockState());}
        Host(BlockPos pos,BlockState state){super(BlockEntityType.Builder.<DeviceEntity>of((p,s)->null,state.getBlock()).build(null),pos,state);}
    }
    static void pair(Host a,int ap,Host b,int bp,String type){a.links.put(ap,new DeviceEntity.Peer(b.getBlockPos().asLong(),bp,CableKind.color(type),"",type));b.links.put(bp,new DeviceEntity.Peer(a.getBlockPos().asLong(),ap,CableKind.color(type),"",type));}
    public static void main(String[] args)throws Exception{
        SputnikRuntimeCheck.main(args);var ledger=new CableLedger();var block=new DeviceBlock(BlockBehaviour.Properties.of(),"router",false);var a=new Host(new BlockPos(0,64,0),block);var b=new Host(new BlockPos(100,64,0),block);
        for(var entry:BuiltInRegistries.ITEM.entrySet())if(entry.getValue() instanceof RoutedCableItem&&!entry.getKey().location().getPath().equals("wall_power_cable")){
            var item=entry.getValue();check(item.getDefaultInstance().getMaxStackSize()==64,"usable cable stacks: "+entry.getKey().location());
            var stack=new ItemStack(item,8);boolean power=item instanceof PowerCableItem;int ap=power?300:0,bp=power?512:1;
            if(power){a.powerLinks.put(ap,new PowerSystem.Peer(b.getBlockPos().asLong(),bp,"a","b",true,List.of()));b.powerLinks.put(bp,new PowerSystem.Peer(a.getBlockPos().asLong(),ap,"b","a",true,List.of()));}
            else pair(a,ap,b,bp,((CableItem)item).cableType);
            CableInventory.install(ledger,a,ap,b,bp,stack,false);check(stack.getCount()==7,"successful connection consumes exactly one "+entry.getKey().location());
            String circuit=power?a.powerLinks.get(ap).circuit():a.links.get(ap).circuit();check(!circuit.isEmpty()&&ledger.active(circuit,CableInventory.end(b,bp,power)),"both physical endpoints share one material record");
            var local=CableInventory.end(a,ap,power);var remote=CableInventory.end(b,bp,power);
            ItemStack returned=CableInventory.claim(ledger,remote,local,circuit,power?"power":((CableItem)item).cableType,power?0:CableKind.color(((CableItem)item).cableType),"");
            check(returned.is(item)&&returned.getCount()==1,"disconnecting the far end refunds the original cable item");
            check(!returned.has(DataComponents.CUSTOM_DATA),"unpainted returned cable stacks with crafted stock");
            check(CableInventory.claim(ledger,local,remote,circuit,power?"power":((CableItem)item).cableType,0,"").isEmpty(),"a stale second endpoint cannot refund again");
            check(!ledger.cables.containsKey(circuit),"both removed ends release the claim entry");
            a.links.clear();b.links.clear();a.powerLinks.clear();b.powerLinks.clear();
        }
        var copper=CableInventory.item("copper");var stack=new ItemStack(copper,4);pair(a,0,b,1,"copper");CableInventory.install(ledger,a,0,b,1,stack,true);String creative=a.links.get(0).circuit();check(stack.getCount()==4&&CableInventory.claim(ledger,CableInventory.end(a,0,false),CableInventory.end(b,1,false),creative,"copper",0,"").isEmpty(),"creative cable neither spends nor generates survival material");
        try{CableInventory.install(ledger,a,0,b,1,stack,false);throw new AssertionError("occupied connection cannot settle twice");}catch(IllegalArgumentException expected){check(stack.getCount()==4,"repeated connection cannot charge for an occupied port");}
        a.links.clear();b.links.clear();pair(a,0,b,1,"serial_dte");var serial=new ItemStack(CableInventory.item("serial_dce"));CableInventory.install(ledger,a,0,b,1,serial,false);var serialPeer=b.links.get(1);var serialRefund=CableInventory.claim(ledger,CableInventory.end(b,1,false),CableInventory.end(a,0,false),serialPeer.circuit(),"serial_dte",CableKind.color("serial_dte"),"");check(serialRefund.is(CableInventory.item("serial_dce")),"canonical reversal of Serial DCE/DTE cannot change the refunded physical item");
        a.links.clear();b.links.clear();var before=stack.getCount();try{CableInventory.install(ledger,a,0,b,1,stack,false);throw new AssertionError("empty ports must reject settlement");}catch(IllegalArgumentException expected){check(stack.getCount()==before,"failed connection costs no item");}
        pair(a,0,b,1,"copper");CableInventory.install(ledger,a,0,b,1,stack,false);var p=a.links.get(0);var q=b.links.get(1);
        var painted=new DeviceEntity.Peer(p.pos(),p.port(),0xff33aa,"Backbone",p.cable(),List.of(new WallCablePath.Point(1,65,2)),p.circuit());
        var saved=DeviceEntity.saveCablePeer(0,painted);var restored=DeviceEntity.loadCablePeer(saved);check(restored.circuit().equals(p.circuit())&&restored.name().equals("Backbone")&&restored.anchors().size()==1,"connection identity, label and wall route survive real NBT");
        var serialized=new com.google.gson.Gson().toJson(ledger);ledger=new com.google.gson.Gson().fromJson(serialized,CableLedger.class);var material=CableInventory.claim(ledger,CableInventory.end(a,0,false),CableInventory.end(b,1,false),p.circuit(),"copper",painted.color(),painted.name());
        check(material.get(DataComponents.CUSTOM_DATA).copyTag().getInt("netlabCableColor")==0xff33aa&&material.get(DataComponents.CUSTOM_NAME).getString().equals("Backbone"),"refund keeps the cable's paint and label");
        ledger=new com.google.gson.Gson().fromJson(new com.google.gson.Gson().toJson(ledger),CableLedger.class);check(CableInventory.claim(ledger,CableInventory.end(b,1,false),CableInventory.end(a,0,false),q.circuit(),"copper",q.color(),q.name()).isEmpty(),"saving/reloading a closed ledger cannot duplicate an unloaded cable");
        a.links.clear();b.links.clear();pair(a,0,b,1,"copper");CableInventory.install(ledger,a,0,b,1,material,false);check(material.isEmpty()&&a.links.get(0).name().equals("Backbone")&&a.links.get(0).color()==0xff33aa,"reinstalling returned wire consumes it and restores paint and label");
        var power=new PowerSystem.Peer(b.getBlockPos().asLong(),512,"left","right",true,List.of(new WallCablePath.Point(2,64,2)),UUID.randomUUID().toString());var powerCopy=PowerSystem.loadPeer(PowerSystem.savePeer(300,power));check(powerCopy.circuit().equals(power.circuit())&&powerCopy.anchors().equals(power.anchors()),"power cable material identity survives NBT with its route");
        assistedRouting();
        System.out.println(checks+" cable material, refunds, front sockets, routing and NBT checks passed; no game launched.");
    }
    static final class Layout implements BlockGetter {
        final Map<BlockPos,BlockState> blocks=new HashMap<>();
        @Override public BlockState getBlockState(BlockPos pos){return blocks.getOrDefault(pos,Blocks.AIR.defaultBlockState());}
        @Override public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos pos){return null;}
        @Override public net.minecraft.world.level.material.FluidState getFluidState(BlockPos pos){return getBlockState(pos).getFluidState();}
        @Override public int getHeight(){return 384;}
        @Override public int getMinBuildHeight(){return -64;}
        void solid(BlockPos pos){blocks.put(pos,Blocks.STONE.defaultBlockState());}
        void put(Host host){blocks.put(host.getBlockPos(),host.getBlockState());}
    }

    static void assistedRouting()throws Exception{
        var config=com.electronwill.nightconfig.core.CommentedConfig.inMemory();
        NetLab.CONFIG.correct(config);
        var loaded=Class.forName("net.neoforged.fml.config.LoadedConfig").getDeclaredConstructors()[0];
        loaded.setAccessible(true);
        NetLab.CONFIG.acceptConfig((net.neoforged.fml.config.IConfigSpec.ILoadedConfig)loaded.newInstance(config,null,null));
        var rackBlock=new RackBlock(BlockBehaviour.Properties.of());
        var bankBlock=new DeviceBlock(BlockBehaviour.Properties.of(),"energy",false);
        var start=new BlockPos(0,64,0);
        var layout=new Layout();
        for(var facing:Direction.Plane.HORIZONTAL){
            var host=new Host(start,rackBlock.defaultBlockState().setValue(DeviceBlock.FACING,facing));
            host.device=new Device("router");host.upperDevice=new Device("switch");
            var middle=new Device("traffic");
            host.setRackBay(2,middle);
            host.rackSupply=true;host.rackSupplyId="rack";
            var markers=PowerGeometry.frontJacks(host,layout);
            check(markers.size()==12,"all three boards and the PSU have their own FE sockets");
            check(PowerSystem.identity(host,514).equals(middle.identity)&&PowerSystem.identity(host,513).equals(host.upperDevice.identity),"middle input uses its own identity and existing upper input is preserved");
            check(PowerSystem.connect(host,320,host,514).startsWith("Кабель питания подключён"),"a PSU output can feed the middle bay");
            check(host.powerLinks.get(320).port()==514&&host.powerLinks.get(514).port()==320,"power peers store the middle input index symmetrically");
            for(int bay:RackLayout.BOTTOM_TO_TOP){
                var board=host.bayDevice(bay);
                for(var jack:PortLayout.jacks(board,true,bay)){
                    var port=CableGeometry.worldPort(host,jack.port());
                    var eye=port.add(Vec3.atLowerCornerOf(facing.getNormal()).scale(2)).add(0,.7,0);
                    var at=eye.lerp(port,1-(jack.z()/2));
                    var hit=new BlockHitResult(at,facing,start,false);
                    check(host.hasPort(jack.port())&&CableGeometry.clickedPort(host,hit,eye)==jack.port(),"front click resolves the rack jack in each facing and bay");
                }
            }
            var face=Vec3.atLowerCornerOf(facing.getNormal());
            for(var marker:markers){
                var transformed=DeviceOrientation.rotate(marker.x(),marker.y(),0,DeviceBlock.turns(host.getBlockState()));
                var at=new Vec3(transformed.x(),transformed.y(),transformed.z()).add(Vec3.atLowerCornerOf(start));
                var hit=new BlockHitResult(at,facing,start,false);
                check(PowerGeometry.clickedFront(host,hit,at.add(face.scale(2)),layout)==marker.port(),
                        "front marker resolves the real FE port for "+facing+" / "+marker.port());
            }
        }

        var rack=new Host(start,rackBlock);
        rack.rackSupply=true;rack.rackSupplyId="rack";
        var bank=new Host(new BlockPos(3,64,0),bankBlock);
        layout.put(rack);layout.put(bank);
        for(int x=-2;x<=5;x++) for(int y=63;y<=67;y++) layout.solid(new BlockPos(x,y,1));
        for(int x=-2;x<=5;x++) for(int z=-2;z<=1;z++) layout.solid(new BlockPos(x,63,z));

        var solver=PowerCableRouting.class.getDeclaredMethod("plan",BlockGetter.class,java.util.function.Predicate.class,
                DeviceEntity.class,int.class,DeviceEntity.class,int.class,List.class,double.class);
        solver.setAccessible(true);
        var side=plan(solver,layout,rack,310,bank,300,List.of(),64);
        check(side.found()&&side.points().stream().allMatch(point->point.z()<1),"the concealed lead stays on the rack side of a flush rear wall");
        check(side.points().stream().anyMatch(point->point.x()<0||point.x()>1),"a wall-backed rack lead exits around its side");
        checkClear(side,layout,Set.of(rack.getBlockPos(),bank.getBlockPos()));
        check(!plan(solver,layout,rack,310,bank,300,List.of(),.5).found(),"the length limit rejects an otherwise valid route");
        var clip=new WallCablePath.Point(1.6,65.2,-.6);
        var guided=plan(solver,layout,rack,310,bank,300,List.of(clip),64);
        check(guided.found()&&guided.points().contains(clip),"a placed wall clip directs the assisted route");
        checkClear(guided,layout,Set.of(rack.getBlockPos(),bank.getBlockPos()));

        layout.solid(start.west());layout.solid(start.east());
        var roof=plan(solver,layout,rack,310,bank,300,List.of(),64);
        check(roof.found()&&roof.points().stream().anyMatch(point->point.y()>65),"blocked lateral exits fall back to the roof");
        checkClear(roof,layout,Set.of(rack.getBlockPos(),bank.getBlockPos()));

        rack.setBlockState(rackBlock.defaultBlockState().setValue(DeviceBlock.RACK_PART,RackBlock.LOWER));
        var upper=new Host(start.above(),rackBlock.defaultBlockState().setValue(DeviceBlock.RACK_PART,RackBlock.UPPER));
        layout.put(rack);layout.put(upper);
        layout.solid(start.west().above());layout.solid(start.east().above());
        var joined=plan(solver,layout,rack,310,bank,300,List.of(),64);
        check(joined.found()&&joined.points().stream().anyMatch(point->point.y()>66),"a paired rack uses the roof of the upper half when both sides are blocked");
        checkClear(joined,layout,Set.of(rack.getBlockPos(),upper.getBlockPos(),bank.getBlockPos()));
        layout.solid(start.above(2));
        check(!plan(solver,layout,rack,310,bank,300,List.of(),64).found(),"a closed rear channel fails without placing a cable");

        var saved=roof.points().subList(1,roof.points().size()-1);
        rack.powerLinks.put(310,new PowerSystem.Peer(bank.getBlockPos().asLong(),300,"rack",bank.device.identity,true,saved,"",true));
        bank.powerLinks.put(300,new PowerSystem.Peer(rack.getBlockPos().asLong(),310,bank.device.identity,"rack",true,saved.reversed(),"",true));
        var cable=new ItemStack(NetLab.POWER_CABLE.get(),2);
        CableInventory.install(new CableLedger(),rack,310,bank,300,cable,false);
        var peer=PowerSystem.loadPeer(PowerSystem.savePeer(310,rack.powerLinks.get(310)));
        check(cable.getCount()==1&&peer.assisted()&&bank.powerLinks.get(300).assisted(),"material settlement and NBT preserve both assisted ends");
        check(PowerGeometry.wireRoute(rack,310,bank,300,peer.anchors(),peer.assisted()).equals(roof.points()),"reloaded rendered route exactly matches the checked route");
        check(PowerGeometry.wireRoute(bank,300,rack,310,bank.powerLinks.get(300).anchors(),true).equals(roof.points().reversed()),"either endpoint renders the same route");
    }

    private static PowerCableRouting.Plan plan(java.lang.reflect.Method solver,Layout layout,Host rack,int a,Host bank,int b,
                                               List<WallCablePath.Point> anchors,double limit)throws Exception{
        return (PowerCableRouting.Plan)solver.invoke(null,layout,(java.util.function.Predicate<BlockPos>)p->true,rack,a,bank,b,anchors,limit);
    }

    private static void checkClear(PowerCableRouting.Plan route,Layout layout,Set<BlockPos> internal){
        boolean clear=route.found();
        for(int i=1;clear&&i<route.points().size();i++){
            var a=CableGeometry.vector(route.points().get(i-1));
            var b=CableGeometry.vector(route.points().get(i));
            int steps=Math.max(1,(int)Math.ceil(a.distanceTo(b)*100));
            for(int step=0;step<=steps;step++){
                var cell=BlockPos.containing(a.lerp(b,step/(double)steps));
                if(!internal.contains(cell)&&!layout.getBlockState(cell).isAir()){clear=false;break;}
            }
        }
        check(clear,"every external route segment stays outside solid obstruction blocks");
    }
}
