package dev.netlab;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class InspectorPackets {
    public record Request(BlockPos pos,int bay,String action,String filter,int page,long frameId) implements CustomPacketPayload {
        public static final Type<Request> TYPE=new Type<>(ResourceLocation.fromNamespaceAndPath(NetLab.ID,"inspector_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf,Request> CODEC=StreamCodec.composite(
                BlockPos.STREAM_CODEC,Request::pos,ByteBufCodecs.VAR_INT,Request::bay,ByteBufCodecs.stringUtf8(16),Request::action,
                ByteBufCodecs.stringUtf8(32),Request::filter,ByteBufCodecs.VAR_INT,Request::page,
                ByteBufCodecs.VAR_LONG,Request::frameId,Request::new);
        @Override public Type<Request> type(){return TYPE;}
    }

    public record Response(BlockPos pos,int bay,String json,boolean open) implements CustomPacketPayload {
        public static final Type<Response> TYPE=new Type<>(ResourceLocation.fromNamespaceAndPath(NetLab.ID,"inspector_response"));
        public static final StreamCodec<RegistryFriendlyByteBuf,Response> CODEC=StreamCodec.composite(
                BlockPos.STREAM_CODEC,Response::pos,ByteBufCodecs.VAR_INT,Response::bay,ByteBufCodecs.stringUtf8(65536),Response::json,
                ByteBufCodecs.BOOL,Response::open,Response::new);
        @Override public Type<Response> type(){return TYPE;}
    }

    static void register(PayloadRegistrar registrar){
        registrar.playToServer(Request.TYPE,Request.CODEC,(request,context)->PacketInspector.handle((ServerPlayer)context.player(),request));
        registrar.playToClient(Response.TYPE,Response.CODEC,(response,context)->dev.netlab.client.PacketInspectorScreen.receive(response));
    }

    private InspectorPackets(){}
}
