package dev.netlab;

import dev.netlab.api.RackDevices;
import dev.netlab.core.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.*;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.UseOnContext;

/** Removes only the pointed bay; its cables are disconnected and configuration travels with the item. */
public final class ScrewdriverItem extends Item {
    public ScrewdriverItem(Properties p){super(p);}
    @Override public InteractionResult useOn(UseOnContext c){
        var l=c.getLevel();var p=c.getClickedPos();var player=c.getPlayer();
        if(player==null||!player.isShiftKeyDown()||!(l.getBlockEntity(p) instanceof DeviceEntity host)||!((DeviceBlock)host.getBlockState().getBlock()).rack)return InteractionResult.PASS;
        if(l.isClientSide)return InteractionResult.SUCCESS;
        if(!player.mayBuild())return InteractionResult.CONSUME;
        var hit=new net.minecraft.world.phys.BlockHitResult(c.getClickLocation(),c.getClickedFace(),p,false);
        int power=PowerGeometry.clicked(host,hit,player);
        int slot=CableGeometry.rackBay(host,hit,player);
        if(slot<0||power>=PowerGeometry.PSU_IN&&power<PowerGeometry.PSU_OUT+8){
            for(int bay=0;bay<host.bayCount();bay++)
                if(!RackDevices.allowed((ServerPlayer)player,host,bay))return InteractionResult.CONSUME;
            if(PowerSystem.removeSupply(host,player)){
                var part=new ItemStack(NetLab.RACK_SUPPLY.get());
                if(!player.addItem(part))player.drop(part,false);
            }
            return InteractionResult.CONSUME;
        }
        if(power>=PowerGeometry.BOARD_IN)slot=power-PowerGeometry.BOARD_IN;
        final int bay=slot;
        var d=host.bayDevice(bay);
        if(d==null||d.kind.equals("rack"))return InteractionResult.CONSUME;
        if(!RackDevices.allowed((ServerPlayer)player,host,slot)){player.displayClientMessage(net.minecraft.network.chat.Component.literal("Нет доступа к устройству"),true);return InteractionResult.CONSUME;}
        var item=RackDevices.item(d);if(item.isEmpty())return InteractionResult.PASS;
        boolean disconnected=host.links.keySet().stream().noneMatch(k->k/128==bay)&&!host.powerLinks.containsKey(PowerGeometry.BOARD_IN+bay);
        if(disconnected&&player instanceof ServerPlayer sp)dev.netlab.api.LearningEvents.emit(sp,"rack.remove",host,slot);
        PowerSystem.disconnect(host,PowerGeometry.BOARD_IN+slot,player);
        for(int port:new java.util.ArrayList<>(host.links.keySet()))if(port/128==bay)host.disconnect(port,player);
        host.setRackBay(slot,null);
        host.changed();if(!player.addItem(item))player.drop(item,false);
        return InteractionResult.CONSUME;
    }
}
