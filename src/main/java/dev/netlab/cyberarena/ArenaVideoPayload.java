package dev.netlab.cyberarena;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

public record ArenaVideoPayload(int sequence, int offset, int total, byte[] bytes) implements CustomPacketPayload {
    public static final int MAX_CHUNK = 28 * 1024;
    public static final int MAX_FRAME = 160 * 1024;
    public static final Type<ArenaVideoPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("netlab", "arena_frame"));
    private static final StreamCodec<RegistryFriendlyByteBuf, ArenaVideoPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, ArenaVideoPayload::sequence,
            ByteBufCodecs.VAR_INT, ArenaVideoPayload::offset,
            ByteBufCodecs.VAR_INT, ArenaVideoPayload::total,
            ByteBufCodecs.byteArray(MAX_CHUNK), ArenaVideoPayload::bytes, ArenaVideoPayload::new);

    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("1").optional();
        registrar.playToServer(TYPE, CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player) ArenaVideo.game(player, payload);
        });
        registrar.playToClient(ArenaVideoStatus.TYPE, ArenaVideoStatus.CODEC,
                (status, context) -> ArenaVideoStatus.clientHandler.accept(status.allowed()));
    }

    @Override public Type<ArenaVideoPayload> type() { return TYPE; }
}
