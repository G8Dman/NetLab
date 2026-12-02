package dev.netlab;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.*;
import dev.netlab.core.WallCablePath;
import dev.netlab.core.PortLayout;
import dev.netlab.core.RackLayout;
import java.util.*;

/** One shape shared by drawing, selection and diagnostic labels. */
public final class CableGeometry {
    public static final int SEGMENTS=24;
    public static Vec3 port(DeviceEntity device,int port){
        var local=mount(device).toDevice(localPort(device,port));var p=dev.netlab.core.DeviceOrientation.rotate(local.x,local.y,local.z,DeviceBlock.turns(device.getBlockState()));
        return new Vec3(p.x(),p.y(),p.z());
    }
    private static DeviceBlock.SocketMount mount(DeviceEntity device){
        var state=device.getBlockState();
        return DeviceBlock.socketMount(state,false,((DeviceBlock) state.getBlock()).rack);
    }
    public static net.minecraft.core.Direction facing(DeviceEntity device){
        var state=device.getBlockState();
        return DeviceBlock.socketFacing(state,false,((DeviceBlock)state.getBlock()).rack);
    }
    private static Vec3 localPort(DeviceEntity device,int port){
        if(device.getBlockState().getBlock() instanceof dev.netlab.cyberarena.ArenaCentralBlock)
            return new Vec3(port == 0 ? .28125 : .71875, .5, 0);
        boolean rack=((DeviceBlock)device.getBlockState().getBlock()).rack;
        double height=rack&&port>=0&&port<128*RackLayout.BAY_COUNT?RackLayout.baseY(port/128)+.125:.13;
        if(!device.hasPort(port))return new Vec3(.5,height,.1);
        var targetDevice=device.portDevice(port);
        if(dev.netlab.core.PortLayout.supported(targetDevice))for(var jack:dev.netlab.core.PortLayout.jacks(targetDevice,rack,port/128))
            if(jack.port()==port)return new Vec3(jack.x(),jack.y(),jack.z());
        return new Vec3((targetDevice.physicalSlot(port%128)+.5)/Math.max(1,targetDevice.physicalPortCount()),height,.1);
    }
    public static Vec3 worldPort(DeviceEntity device,int port){return port(device,port).add(Vec3.atLowerCornerOf(device.getBlockPos()));}
    public static List<WallCablePath.Point> route(DeviceEntity a,int ap,DeviceEntity b,int bp,List<WallCablePath.Point> anchors){
        var start=worldPort(a,ap);var end=worldPort(b,bp);
        var na=Vec3.atLowerCornerOf(facing(a).getNormal());
        var nb=Vec3.atLowerCornerOf(facing(b).getNormal());
        return WallCablePath.between(PowerGeometry.fixedPoint(start),PowerGeometry.fixedPoint(start.add(na.scale(.12))),anchors,PowerGeometry.fixedPoint(end.add(nb.scale(.12))),PowerGeometry.fixedPoint(end));
    }
    public static Vec3 vector(WallCablePath.Point point){return new Vec3(point.x(),point.y(),point.z());}
    public static Vec3 point(Vec3 a,Vec3 b,double t){
        // Low laptop sockets must not pull the wire below the supporting block's top surface.
        double lower=Math.min(a.y,b.y),clearance=Math.max(0,lower-Math.floor(lower)-.025);
        double sag=Math.min(Math.min(.7,a.distanceTo(b)*.04),clearance);
        return a.lerp(b,t).add(0,-4*sag*t*(1-t),0);
    }
    public record Hit(DeviceEntity device,int port,Vec3 point,double distance) {}
    public static Hit pick(Player player){
        Vec3 eye=player.getEyePosition(),end=eye.add(player.getLookAngle().scale(player.blockInteractionRange()));
        var wall=player.level().clip(new ClipContext(eye,end,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,player));
        if(wall.getType()!=HitResult.Type.MISS)end=wall.getLocation();
        if(eye.distanceToSqr(end)<1e-8)return null;
        Hit best=null;
        for(var d:DeviceEntity.loaded(player.level()))for(var entry:d.links.entrySet()){
            var peer=entry.getValue();if(d.getBlockPos().asLong()>peer.pos()||d.getBlockPos().asLong()==peer.pos()&&entry.getKey()>peer.port())continue;
            BlockPos target=BlockPos.of(peer.pos());
            if(!player.level().hasChunkAt(target)||!(player.level().getBlockEntity(target) instanceof DeviceEntity other))continue;
            var path=route(d,entry.getKey(),other,peer.port(),peer.anchors());
            var candidate=WallCablePath.pick(path,PowerGeometry.fixedPoint(eye),PowerGeometry.fixedPoint(end),.12);
            if(candidate!=null&&(best==null||candidate.distance()<best.distance()))best=new Hit(d,entry.getKey(),vector(candidate.point()),candidate.distance());
        }
        return best;
    }
    public static int clickedPort(DeviceEntity device,BlockHitResult hit,Player player){
        return clickedPort(device,hit,player.getEyePosition());
    }
    public static int clickedPort(DeviceEntity device,BlockHitResult hit,Vec3 eyePosition){
        boolean rack=((DeviceBlock)device.getBlockState().getBlock()).rack;
        if(hit.getDirection()==facing(device)){
            var eye=local(device,eyePosition);var at=local(device,hit.getLocation());int bay=0;
            if(rack)bay=RackLayout.bayAt(PortLayout.project(true,eye.x,eye.y,eye.z,at.x,at.y,at.z).y());
            var target=device.portDevice(bay*128);
            if(dev.netlab.core.PortLayout.supported(target))return dev.netlab.core.PortLayout.pickRay(target,rack,bay,eye.x,eye.y,eye.z,at.x,at.y,at.z);
        }
        return clickedPort(device,hit);
    }
    private static Vec3 local(DeviceEntity device,Vec3 world){
        var at=world.subtract(Vec3.atLowerCornerOf(device.getBlockPos()));var p=dev.netlab.core.DeviceOrientation.inverse(at.x,at.y,at.z,DeviceBlock.turns(device.getBlockState()));return mount(device).toPanel(new Vec3(p.x(),p.y(),p.z()));
    }
    public static int rackBay(DeviceEntity device,BlockHitResult hit,Player player){
        int atFace=RackLayout.bayAt(hit.getLocation().y-device.getBlockPos().getY());
        if(atFace<0||hit.getDirection()!=facing(device))return atFace;
        var eye=local(device,player.getEyePosition());var at=local(device,hit.getLocation());
        return RackLayout.bayAt(PortLayout.project(true,eye.x,eye.y,eye.z,at.x,at.y,at.z).y());
    }
    public static int clickedPort(DeviceEntity device,BlockHitResult hit){
        var at=local(device,hit.getLocation());
        if(device.getBlockState().getBlock() instanceof dev.netlab.cyberarena.ArenaCentralBlock){
            if(hit.getDirection()!=facing(device)||Math.abs(at.y-.5)>.14)return -1;
            if(Math.abs(at.x-.28125)<.13)return 0;
            return Math.abs(at.x-.71875)<.13?128:-1;
        }
        boolean rack=((DeviceBlock)device.getBlockState().getBlock()).rack;
        int offset=rack?128*RackLayout.bayAt(at.y):0;
        var target=device.portDevice(offset);if(target==null||target.physicalPortCount()==0)return -1;
        if(dev.netlab.core.PortLayout.supported(target)){
            if(hit.getDirection()!=facing(device))return -1;
            return PortLayout.pick(target,rack,offset/128,
                at.x,at.y);
        }
        return offset+target.physicalPortIndex(Math.clamp((int)(at.x*target.physicalPortCount()),0,target.physicalPortCount()-1));
    }
}
