package dev.netlab;

import dev.netlab.core.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/** Wired and wireless topology assembled only from already loaded devices. */
public final class WirelessWorld {
    public static Network network(Level level){
        return network(level,true);
    }
    public static Network network(Level level,boolean extensions){
        return network(level,extensions,true);
    }
    /** A view of wired links and the last Wi-Fi associations made by the simulation. */
    public static Network topologySnapshot(Level level) {
        return network(level,false,false);
    }
    private static Network network(Level level,boolean extensions,boolean simulate){
        var n=new Network();n.mbps=NetLab.BANDWIDTH.get();n.latencyMs=NetLab.LATENCY.get();
        if(simulate&&level instanceof net.minecraft.server.level.ServerLevel server)n.vpnCommand=(id,line)->dev.netlab.api.VpnStore.get(server).configure(n,id,line);
        var positions=new HashMap<Long,Wireless.Position>();var entities=new HashMap<Long,DeviceEntity>();
        for(var e:DeviceEntity.loaded(level)){
            if(n.devices.size()>=1022)break;
            var pos=e.getBlockPos();
            entities.put(pos.asLong(),e);
            var point=new Wireless.Position(pos.getX(),pos.getY(),pos.getZ());
            for(int bay=0;bay<e.bayCount();bay++){
                var board=e.bayDevice(bay);
                if(board==null)continue;
                long id=e.slotId(bay);
                n.devices.put(id,board);positions.put(id,point);
            }
        }
        for(var e:entities.values())for(var entry:e.links.entrySet()){
            long id=e.getBlockPos().asLong();var peer=entry.getValue();var other=entities.get(peer.pos());if(other==null)continue;
            if(!e.hasPort(entry.getKey())||!other.hasPort(peer.port()))continue;
            var back=other.links.get(peer.port());if(back==null||back.pos()!=id||back.port()!=entry.getKey()||!back.circuit().equals(peer.circuit())||!CableInventory.active(e,entry.getKey(),peer.pos(),peer.port(),false,peer.circuit()))continue;
            if(id<peer.pos()||id==peer.pos()&&entry.getKey()<peer.port())
                n.wires.add(new Network.Wire(new Network.Endpoint(e.slotId(entry.getKey()/128),entry.getKey()%128),new Network.Endpoint(other.slotId(peer.port()/128),peer.port()%128),dev.netlab.core.WallCablePath.length(CableGeometry.route(e,entry.getKey(),other,peer.port(),peer.anchors())),peer.cable()));
        }
        if(simulate){
            Wireless.rebuild(n,positions);
            if(level instanceof net.minecraft.server.level.ServerLevel server)Simulation.bind(server,n);
        }else Wireless.addAssociatedLinks(n,positions);
        if(extensions)for(var hook:dev.netlab.api.TopologyExtensions.BUILD)hook.accept(level,n);
        if(level instanceof net.minecraft.server.level.ServerLevel server)
            dev.netlab.cyberarena.ArenaMatchEvents.isolate(server,n,id->devicePosition(level,id));
        return n;
    }
    public static BlockPos devicePosition(Level level,long id){return RackAddress.decode(level,id).pos();}
    public static Map<Long,Wireless.Position> positions(Level level){var out=new HashMap<Long,Wireless.Position>();for(var e:DeviceEntity.loaded(level)){
        var p=e.getBlockPos();var point=new Wireless.Position(p.getX(),p.getY(),p.getZ());
        for(int bay=0;bay<e.bayCount();bay++)if(e.bayDevice(bay)!=null)out.put(e.slotId(bay),point);
    }return out;}
    public static void changed(Level level,Network n){for(long id:n.changed){var pos=RackAddress.decode(level,id).pos();if(level.hasChunkAt(pos)&&level.getBlockEntity(pos) instanceof DeviceEntity e)e.changed();}}
}
