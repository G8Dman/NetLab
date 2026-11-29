package dev.netlab;

import com.google.gson.Gson;
import dev.netlab.api.RackDevices;
import dev.netlab.core.Device;
import dev.netlab.core.Hardware;
import dev.netlab.core.Network;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.*;
import java.util.function.BooleanSupplier;

/** An opt-in, in-memory log of simulated frames at the selected switch. */
public final class PacketInspector {
    public static final int CAPACITY=256;
    public static final int BYTES_PER_PAGE=384;
    private static final int BYTE_BUDGET=2*1024*1024, PAGE_SIZE=12;
    public static final Gson JSON=new Gson();
    public record Frame(long id,long time,String direction,String port,String peer,String protocol,int vlan,
                        boolean dropped,int size,Network.FrameHeaders headers,boolean encrypted,
                        int payloadSize){}
    public record Payload(long id,int index,String hex,String text,boolean available){}
    public record Page(String switchName,boolean active,boolean powered,int page,int pages,int count,
                       String filter,List<Frame> frames,String message,Payload payload){}
    private record Captured(Frame frame,byte[] bytes){}

    static final class Buffer {
        final Deque<Captured> frames=new ArrayDeque<>();
        boolean active;
        long sequence, revision;
        int payloadBytes;

        void add(Frame frame,byte[] bytes){
            if(bytes.length>BYTE_BUDGET)return;
            while(frames.size()>=CAPACITY||payloadBytes+bytes.length>BYTE_BUDGET)
                payloadBytes-=frames.removeFirst().bytes().length;
            frames.addLast(new Captured(frame,bytes));
            payloadBytes+=bytes.length;
        }

        void reset(){
            frames.clear();
            payloadBytes=0;
            revision++;
        }

        Payload payload(long id,int page){
            for(var entry:frames){
                if(entry.frame().id()!=id)continue;
                byte[] bytes=entry.bytes();
                int index=Math.clamp(page,0,Math.max(0,(bytes.length-1)/BYTES_PER_PAGE));
                int offset=index*BYTES_PER_PAGE;
                byte[] part=Arrays.copyOfRange(bytes,offset,Math.min(offset+BYTES_PER_PAGE,bytes.length));
                return new Payload(id,index,HEX.formatHex(part),entry.frame().encrypted()?"":printable(part),true);
            }
            return new Payload(id,page,"","",false);
        }
    }

    private static final Map<Device,Buffer> BUFFERS=new WeakHashMap<>();
    private static final Map<ServerPlayer,long[]> REQUESTS=new WeakHashMap<>();
    private static final HexFormat HEX=HexFormat.ofDelimiter(" ");

    public static boolean installed(Device device){
        return device!=null&&device.kind.equals("switch")&&device.hardware!=null
                &&Hardware.PACKET_ANALYZER.equals(device.hardware.modules.get("capture0"));
    }

    static void remove(Device device){BUFFERS.remove(device);}
    static void clear(){BUFFERS.clear();REQUESTS.clear();}

    static void schedule(ServerLevel level,Network network,Network.Traffic hop,BooleanSupplier valid){
        schedule(level,network,hop,hop.from(),hop.to(),"TX",hop.start(),valid);
        schedule(level,network,hop,hop.to(),hop.from(),"RX",hop.finish(),valid);
    }

    private static void schedule(ServerLevel level,Network network,Network.Traffic hop,Network.Endpoint local,
                                 Network.Endpoint remote,String direction,long due,BooleanSupplier valid){
        var device=network.devices.get(local.device());
        var buffer=BUFFERS.get(device);
        if(buffer==null||!buffer.active||!installed(device)||!Hardware.powered(device))return;
        long revision=buffer.revision;
        var capture=network.wirePayloads.get(hop);
        byte[] bytes=capture==null?new byte[0]:capture.bytes();
        var headers=capture==null?null:capture.headers();
        boolean encrypted=capture!=null&&capture.encrypted();
        String port=portName(device,local.port());
        var peer=network.devices.get(remote.device());
        String peerName=peer==null?"—":peer.hostname+" / "+portName(peer,remote.port());
        Simulation.after(level,due,()->{
            if(BUFFERS.get(device)!=buffer||!buffer.active||buffer.revision!=revision||!installed(device)||!valid.getAsBoolean())return false;
            buffer.add(new Frame(++buffer.sequence,due,direction,port,peerName,hop.protocol(),hop.vlan(),
                    hop.dropped(),hop.bytes(),headers,encrypted,bytes.length),bytes);
            return true;
        });
    }

    private static String portName(Device device,int port){
        return port>=0&&port<device.ports.size()?device.portName(port):"порт "+port;
    }

    static String printable(byte[] bytes){
        return new String(bytes,java.nio.charset.StandardCharsets.UTF_8).replaceAll("[\\p{C}§]","·");
    }

    public static void handle(ServerPlayer player,InspectorPackets.Request request){
        var level=player.serverLevel();var pos=request.pos();int bay=request.bay();
        if(bay<0||bay>=dev.netlab.core.RackLayout.BAY_COUNT||player.distanceToSqr(pos.getCenter())>64||!player.mayBuild()||!level.hasChunkAt(pos)
                ||!(level.getBlockEntity(pos) instanceof DeviceEntity host)||!RackDevices.allowed(player,host,bay))return;
        var device=host.portDevice(bay*128);
        if(!installed(device))return;
        long now=level.getGameTime();var budget=REQUESTS.computeIfAbsent(player,p->new long[]{now,0});
        if(now<budget[0]||now-budget[0]>=20){budget[0]=now;budget[1]=0;}
        if(++budget[1]>10)return;
        var buffer=BUFFERS.computeIfAbsent(device,d->new Buffer());
        String message="";
        boolean powered=Hardware.powered(device);
        Payload payload=null;
        switch(request.action()){
            case "start"->{if(powered&&!buffer.active){buffer.active=true;buffer.revision++;}else if(!powered)message="Включи питание коммутатора";}
            case "stop"->{buffer.active=false;buffer.revision++;}
            case "clear"->buffer.reset();
            case "data"->payload=buffer.payload(request.frameId(),request.page());
            case "open","refresh"->{}
            default->{return;}
        }
        String filter=request.filter().strip().toUpperCase(Locale.ROOT);
        if(!filter.matches("[A-Z0-9 /_-]{0,32}"))filter="";
        var matches=new ArrayList<Frame>();
        for(var it=buffer.frames.descendingIterator();it.hasNext();){
            var frame=it.next().frame();
            if((frame.protocol()+" "+frame.direction()).contains(filter))matches.add(frame);
        }
        int pages=Math.max(1,(matches.size()+PAGE_SIZE-1)/PAGE_SIZE);
        int page=Math.clamp(request.page(),0,pages-1);
        var rows=matches.subList(page*PAGE_SIZE,Math.min(matches.size(),(page+1)*PAGE_SIZE));
        var data=new Page(device.hostname,buffer.active,powered,page,pages,matches.size(),filter,List.copyOf(rows),message,payload);
        PacketDistributor.sendToPlayer(player,new InspectorPackets.Response(pos,bay,JSON.toJson(data),request.action().equals("open")));
    }

    private PacketInspector(){}
}
