package dev.netlab.cyberarena;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record ArenaVideoStatus(boolean allowed) implements CustomPacketPayload {
    public static final Type<ArenaVideoStatus> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("netlab", "arena_video_status"));
    static final StreamCodec<RegistryFriendlyByteBuf, ArenaVideoStatus> CODEC =
            ByteBufCodecs.BOOL.map(ArenaVideoStatus::new, ArenaVideoStatus::allowed).cast();
    static java.util.function.Consumer<Boolean> clientHandler = ignored -> {};

    public static void clientHandler(java.util.function.Consumer<Boolean> handler) { clientHandler = handler; }

    @Override public Type<ArenaVideoStatus> type() { return TYPE; }
}
