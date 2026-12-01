package dev.netlab;

import com.google.gson.Gson;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.io.IOException;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.*;

public final class ProjectorPackets {
    public record Settings(String source,ProjectorEntity.Size size,String status,boolean loading){}
    public static final Gson JSON=new Gson();
    private static final Executor IO=new ThreadPoolExecutor(2,2,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(16),
            runnable->{var thread=new Thread(runnable,"NetLab projector image");thread.setDaemon(true);return thread;});
    private static final Map<ServerPlayer,long[]> READS=new WeakHashMap<>();

    public record Change(BlockPos pos,String source,float distance,float width,float height) implements CustomPacketPayload {
        public static final Type<Change> TYPE=new Type<>(id("projector_change"));
        public static final StreamCodec<RegistryFriendlyByteBuf,Change> CODEC=StreamCodec.composite(BlockPos.STREAM_CODEC,Change::pos,
                ByteBufCodecs.stringUtf8(1024),Change::source,ByteBufCodecs.FLOAT,Change::distance,ByteBufCodecs.FLOAT,Change::width,
                ByteBufCodecs.FLOAT,Change::height,Change::new);
        @Override public Type<Change> type(){return TYPE;}
    }

    public record Status(BlockPos pos,String json,boolean open) implements CustomPacketPayload {
        public static final Type<Status> TYPE=new Type<>(id("projector_status"));
        public static final StreamCodec<RegistryFriendlyByteBuf,Status> CODEC=StreamCodec.composite(BlockPos.STREAM_CODEC,Status::pos,
                ByteBufCodecs.stringUtf8(4096),Status::json,ByteBufCodecs.BOOL,Status::open,Status::new);
        @Override public Type<Status> type(){return TYPE;}
    }

    public record Fetch(BlockPos pos,String digest) implements CustomPacketPayload {
        public static final Type<Fetch> TYPE=new Type<>(id("projector_fetch"));
        public static final StreamCodec<RegistryFriendlyByteBuf,Fetch> CODEC=StreamCodec.composite(BlockPos.STREAM_CODEC,Fetch::pos,
                ByteBufCodecs.stringUtf8(64),Fetch::digest,Fetch::new);
        @Override public Type<Fetch> type(){return TYPE;}
    }

    public record Image(BlockPos pos,String digest,byte[] data) implements CustomPacketPayload {
        public static final Type<Image> TYPE=new Type<>(id("projector_image"));
        public static final StreamCodec<RegistryFriendlyByteBuf,Image> CODEC=StreamCodec.composite(BlockPos.STREAM_CODEC,Image::pos,
                ByteBufCodecs.stringUtf8(64),Image::digest,ByteBufCodecs.byteArray(ProjectorImages.MAX_BYTES),Image::data,Image::new);
        @Override public Type<Image> type(){return TYPE;}
    }

    private static ResourceLocation id(String name){return ResourceLocation.fromNamespaceAndPath(NetLab.ID,name);}

    static void register(PayloadRegistrar registrar){
        ProjectorHdmi.register(registrar);
        registrar.playToServer(Change.TYPE,Change.CODEC,(q,c)->change((ServerPlayer)c.player(),q));
        registrar.playToServer(Fetch.TYPE,Fetch.CODEC,(q,c)->fetch((ServerPlayer)c.player(),q));
        registrar.playToClient(Status.TYPE,Status.CODEC,(q,c)->dev.netlab.client.ProjectorScreen.receive(q));
        registrar.playToClient(Image.TYPE,Image.CODEC,(q,c)->dev.netlab.client.ProjectorRenderer.receive(q));
    }

    public static void status(ServerPlayer player,ProjectorEntity projector,boolean open,String text){
        PacketDistributor.sendToPlayer(player,new Status(projector.getBlockPos(),
                JSON.toJson(new Settings(projector.source(),projector.size(),text,projector.loading())),open));
    }

    private static ProjectorEntity nearby(ServerPlayer player,BlockPos pos,double range){
        var level=player.serverLevel();
        return player.distanceToSqr(pos.getCenter())<=range*range&&level.hasChunkAt(pos)
                &&level.getBlockEntity(pos) instanceof ProjectorEntity projector&&!projector.isRemoved()?projector:null;
    }

    private static void change(ServerPlayer player,Change message){
        if(!dev.netlab.cyberarena.ArenaMatchEvents.equipmentAllowed(player,message.pos()))return;
        var projector=nearby(player,message.pos(),8);
        if(projector==null||!projector.canEdit(player))return;
        ProjectorEntity.Size size;
        try{size=new ProjectorEntity.Size(message.distance(),message.width(),message.height());}
        catch(IllegalArgumentException error){status(player,projector,false,error.getMessage());return;}
        String source=message.source().strip();
        if(source.isEmpty()){
            projector.apply("","",size);
            status(player,projector,false,"Проекция выключена");
            return;
        }
        if(projector.loading()){status(player,projector,false,"Изображение уже загружается");return;}
        var level=player.serverLevel();var server=level.getServer();
        var root=server.getWorldPath(LevelResource.ROOT);
        long operation=projector.begin();
        status(player,projector,false,"Загрузка изображения…");
        try{
            IO.execute(()->{
                String digest="",failure="";
                try{digest=ProjectorImages.store(root,source);}
                catch(IllegalArgumentException error){failure=error.getMessage();}
                catch(IOException error){failure=error.getMessage()==null?"Не удалось загрузить изображение":error.getMessage();}
                catch(RuntimeException error){failure="Не удалось обработать изображение";}
                String accepted=digest,problem=cleanError(failure);
                server.execute(()->{
                    if(!level.hasChunkAt(message.pos())||level.getBlockEntity(message.pos())!=projector||!projector.complete(operation))return;
                    if(!dev.netlab.cyberarena.ArenaMatchEvents.equipmentAllowed(player,level,message.pos()))return;
                    if(!accepted.isEmpty())projector.apply(source,accepted,size);
                    if(!player.hasDisconnected()&&player.serverLevel()==level&&nearby(player,message.pos(),8)==projector&&projector.canEdit(player))
                        status(player,projector,false,accepted.isEmpty()?problem:"Изображение загружено");
                });
            });
        }catch(RejectedExecutionException error){projector.complete(operation);status(player,projector,false,"Загрузчик занят. Попробуй позже");}
    }

    private static String cleanError(String error){
        if(error==null||error.isBlank())return "Не удалось загрузить изображение";
        if(error.length()>180||error.contains("/")||error.contains("\\"))return "Не удалось загрузить изображение";
        return error.replaceAll("[\\p{Cntrl}§]"," ");
    }

    private static void fetch(ServerPlayer player,Fetch request){
        var projector=nearby(player,request.pos(),96);
        if(projector==null||!ProjectorImages.validDigest(request.digest())||!projector.image().equals(request.digest()))return;
        var level=player.serverLevel();var server=level.getServer();
        long now=level.getGameTime();var budget=READS.computeIfAbsent(player,p->new long[]{now,0});
        if(now<budget[0]||now-budget[0]>=20){budget[0]=now;budget[1]=0;}
        if(++budget[1]>8)return;
        var root=server.getWorldPath(LevelResource.ROOT);
        try{IO.execute(()->{
            byte[] bytes;
            try{bytes=ProjectorImages.read(root,request.digest());}catch(IOException error){return;}
            server.execute(()->{
                if(!player.hasDisconnected()&&player.serverLevel()==level&&nearby(player,request.pos(),96)==projector
                        &&projector.image().equals(request.digest()))PacketDistributor.sendToPlayer(player,new Image(request.pos(),request.digest(),bytes));
            });
        });}catch(RejectedExecutionException ignored){}
    }

    private ProjectorPackets(){}
}
