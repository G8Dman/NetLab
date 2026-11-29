package dev.netlab;

import dev.netlab.core.WallCablePath;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import java.util.*;

public final class PowerCableItem extends RoutedCableItem {
    private final boolean legacy;
    public PowerCableItem(Properties p){this(p,false);}
    /** Hidden registry alias: old debug items become ordinary power cables in inventories. */
    public PowerCableItem(Properties p,boolean legacy){super(p);this.legacy=legacy;}
    @Override public Component getName(ItemStack stack){return Component.translatable("item.netlab.power_cable");}
    @Override public void inventoryTick(ItemStack stack,Level level,net.minecraft.world.entity.Entity entity,int slot,boolean selected){
        if(legacy&&!level.isClientSide&&entity instanceof Player player&&player.getInventory().getItem(slot)==stack)
            player.getInventory().setItem(slot,stack.transmuteCopy(NetLab.POWER_CABLE.get()));
    }
    @Override protected int pick(DeviceEntity h,BlockHitResult hit,Player p){
        int rear=PowerGeometry.clicked(h,hit,p);
        return rear>=0?rear:PowerGeometry.clickedFront(h,hit,p.getEyePosition(),p.level());
    }
    @Override protected boolean assisted(DeviceEntity host,BlockHitResult hit){return hit.getDirection()!=PowerGeometry.facing(host);}
    @Override protected String identity(DeviceEntity h,int port){return PowerSystem.identity(h,port);}
    @Override protected boolean occupied(DeviceEntity h,int port){return h.powerLinks.containsKey(port);}
    @Override protected void disconnect(DeviceEntity h,int port,Player player){PowerSystem.disconnect(h,port,player);}
    @Override protected List<WallCablePath.Point> path(DeviceEntity a,int ap,DeviceEntity b,int bp,List<WallCablePath.Point> anchors){return PowerGeometry.fixedRoute(a,ap,b,bp,anchors);}
    @Override protected Connection connect(DeviceEntity a,int ap,DeviceEntity b,int bp,List<WallCablePath.Point> anchors){
        return connect(a,ap,b,bp,anchors,false);
    }
    @Override protected Connection connect(DeviceEntity a,int ap,DeviceEntity b,int bp,List<WallCablePath.Point> anchors,boolean assisted){
        String problem=PowerSystem.connectionProblem(a,ap,b,bp);
        if(problem!=null)return new Connection(false,problem);
        if(assisted){
            var plan=PowerCableRouting.plan(a,ap,b,bp,anchors,NetLab.MAX_LENGTH.get());
            if(!plan.found())return new Connection(false,plan.error());
            anchors=plan.points().subList(1,plan.points().size()-1);
        }
        String message=PowerSystem.connect(a,ap,b,bp,anchors,assisted);
        var peer=a.powerLinks.get(ap);
        return new Connection(peer!=null&&peer.pos()==b.getBlockPos().asLong()&&peer.port()==bp,message);
    }
    @Override protected List<WallCablePath.Point> aimedPath(ServerPlayer player,DeviceEntity start,int port,List<WallCablePath.Point> anchors,boolean assisted){
        var ray=player.pick(player.blockInteractionRange(),1,false);
        if(!(ray instanceof BlockHitResult hit)||ray.getType()!=net.minecraft.world.phys.HitResult.Type.BLOCK
                ||!(player.serverLevel().getBlockEntity(hit.getBlockPos()) instanceof DeviceEntity end))return null;
        int target=pick(end,hit,player);
        if(target<0||PowerSystem.connectionProblem(start,port,end,target)!=null)return null;
        if(!assisted&&!assisted(end,hit))return path(start,port,end,target,anchors);
        var plan=PowerCableRouting.plan(start,port,end,target,anchors,NetLab.MAX_LENGTH.get());
        return plan.found()?plan.points():null;
    }
    @Override protected String portHint(){return "Нажми разъём FE сзади или метку спереди. На шкафе сначала установи блок питания.";}
    @Override public void appendHoverText(ItemStack stack,TooltipContext context,List<Component> lines,net.minecraft.world.item.TooltipFlag flag){
        super.appendHoverText(stack,context,lines,flag);
        lines.add(Component.literal("Передние метки FE включают автоматическую укладку."));
    }
    @Override protected int color(){return 0xe7a52b;}
}
