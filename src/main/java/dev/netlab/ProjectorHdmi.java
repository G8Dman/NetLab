package dev.netlab;

import dev.netlab.core.Hardware;
import dev.netlab.core.ProjectionFrame;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

public final class ProjectorHdmi {
    private static final int LEASE_TICKS = 60;
    // Empty View ends the display. One byte announces HDMI before the first JPEG.
    private static final byte[] START = { 1 };
    private static final Map<ServerPlayer, Session> PRESENTERS = new WeakHashMap<>();
    public static BiPredicate<ServerPlayer, BlockPos> browserAllowed = (player, pos) -> false;
    public static Consumer<State> clientState = state -> {};

    private record Wire(ProjectorEntity projector, String circuit, String laptop, long epoch) {}
    private static final class Session {
        final ServerLevel level;
        final BlockPos pc;
        final Wire wire;
        long expires, nextFrame;
        Session(ServerLevel level, BlockPos pc, Wire wire) {
            this.level = level;
            this.pc = pc;
            this.wire = wire;
            this.expires = level.getGameTime() + LEASE_TICKS;
        }
    }

    public record Toggle(BlockPos pc, boolean enabled) implements CustomPacketPayload {
        public static final Type<Toggle> TYPE = new Type<>(id("hdmi_toggle"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Toggle> CODEC = StreamCodec.composite(
                BlockPos.STREAM_CODEC, Toggle::pc, ByteBufCodecs.BOOL, Toggle::enabled, Toggle::new);
        @Override public Type<Toggle> type() { return TYPE; }
    }

    public record State(BlockPos pc, boolean enabled, String message) implements CustomPacketPayload {
        public static final Type<State> TYPE = new Type<>(id("hdmi_state"));
        public static final StreamCodec<RegistryFriendlyByteBuf, State> CODEC = StreamCodec.composite(
                BlockPos.STREAM_CODEC, State::pc, ByteBufCodecs.BOOL, State::enabled,
                ByteBufCodecs.stringUtf8(256), State::message, State::new);
        @Override public Type<State> type() { return TYPE; }
    }

    public record Submit(BlockPos pc, byte[] pixels) implements CustomPacketPayload {
        public static final Type<Submit> TYPE = new Type<>(id("hdmi_submit"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Submit> CODEC = StreamCodec.composite(
                BlockPos.STREAM_CODEC, Submit::pc, ByteBufCodecs.byteArray(ProjectionFrame.MAX_BYTES), Submit::pixels, Submit::new);
        @Override public Type<Submit> type() { return TYPE; }
    }

    public record View(BlockPos projector, byte[] pixels) implements CustomPacketPayload {
        public static final Type<View> TYPE = new Type<>(id("hdmi_view"));
        public static final StreamCodec<RegistryFriendlyByteBuf, View> CODEC = StreamCodec.composite(
                BlockPos.STREAM_CODEC, View::projector, ByteBufCodecs.byteArray(ProjectionFrame.MAX_BYTES), View::pixels, View::new);
        @Override public Type<View> type() { return TYPE; }
        public boolean starting() { return pixels.length == 1 && pixels[0] == START[0]; }
    }

    private static ResourceLocation id(String name) { return ResourceLocation.fromNamespaceAndPath(NetLab.ID, name); }

    static void register(PayloadRegistrar registrar) {
        registrar.playToServer(Toggle.TYPE, Toggle.CODEC, (p,c) -> toggle((ServerPlayer)c.player(),p));
        registrar.playToServer(Submit.TYPE, Submit.CODEC, (p,c) -> relay((ServerPlayer)c.player(),p));
        registrar.playToClient(State.TYPE, State.CODEC, (p,c) -> clientState.accept(p));
        registrar.playToClient(View.TYPE, View.CODEC, (p,c) -> dev.netlab.client.ProjectorRenderer.receiveHdmi(p));
    }

    private static Wire wire(ServerPlayer player, BlockPos pc) {
        var level = player.serverLevel();
        if (!level.hasChunkAt(pc) || player.distanceToSqr(pc.getCenter()) > 64
                || !(level.getBlockEntity(pc) instanceof DeviceEntity laptop)
                || !laptop.getBlockState().is(NetLab.LAPTOP.get()) || !Hardware.powered(laptop.device)
                || !browserAllowed.test(player, pc)) return null;
        int out = laptop.device.findInterface("HDMIOut",false);
        var end = laptop.links.get(out);
        if (end == null || !end.cable().equals("hdmi") || end.port() != 0) return null;
        var pos = BlockPos.of(end.pos());
        if (!level.hasChunkAt(pos) || !(level.getBlockEntity(pos) instanceof ProjectorEntity projector)) return null;
        var back = projector.links.get(0);
        if (back == null || back.pos() != pc.asLong() || back.port() != out
                || !back.circuit().equals(end.circuit()) || !back.cable().equals("hdmi")
                || !CableInventory.active(laptop,out,end.pos(),0,false,end.circuit())) return null;
        return new Wire(projector,end.circuit(),laptop.device.identity,laptop.portEpoch(out));
    }

    private static void toggle(ServerPlayer player, Toggle request) {
        if (!request.enabled()) {
            var previous = PRESENTERS.get(player);
            if (previous != null && previous.pc.equals(request.pc())) clear(player,previous);
            return;
        }
        var wire = wire(player,request.pc());
        if (wire == null) {
            state(player,request.pc(),false,"Подключи HDMI OUT ноутбука напрямую к HDMI IN проектора");
            return;
        }
        var level = player.serverLevel();
        long now = level.getGameTime();
        for (var entry : PRESENTERS.entrySet()) {
            var session = entry.getValue();
            if (entry.getKey() != player && session.wire.projector() == wire.projector()
                    && session.expires >= now && !entry.getKey().hasDisconnected()) {
                state(player,request.pc(),false,"Проектор уже показывает другой браузер");
                return;
            }
        }
        PRESENTERS.entrySet().removeIf(entry -> entry.getKey() != player && entry.getValue().wire.projector() == wire.projector());
        var previous = PRESENTERS.get(player);
        if (previous != null) clear(player,previous);
        var session = new Session(level,request.pc(),wire);
        PRESENTERS.put(player,session);
        broadcast(session,START);
        state(player,request.pc(),true,"Страница браузера видна игрокам рядом с проектором");
    }

    private static void relay(ServerPlayer player, Submit message) {
        var session = PRESENTERS.get(player);
        if (session == null || !session.pc.equals(message.pc())) return;
        long now = player.serverLevel().getGameTime();
        if (now < session.nextFrame && session.level == player.serverLevel()) return;
        if (!valid(player,session)) {
            stop(player,session);
            return;
        }
        session.nextFrame = now + 1;
        if (!ProjectionFrame.valid(message.pixels())) return;
        session.expires = now + LEASE_TICKS;
        broadcast(session,message.pixels());
    }

    private static boolean valid(ServerPlayer player, Session session) {
        return !player.hasDisconnected() && session.level == player.serverLevel()
                && session.level.getGameTime() <= session.expires
                && session.wire.equals(wire(player,session.pc));
    }

    static void tick(ServerTickEvent.Post event) {
        if (event.getServer().getTickCount() % 10 != 0) return;
        for (var entry : new ArrayList<>(PRESENTERS.entrySet())) {
            var player = entry.getKey();
            var session = entry.getValue();
            if (player == null) continue;
            if (!valid(player,session)) stop(player,session);
        }
    }

    private static void stop(ServerPlayer player, Session session) {
        clear(player,session);
        if (!player.hasDisconnected()) state(player,session.pc,false,"Связь HDMI прервана");
    }

    private static void clear(ServerPlayer player, Session session) {
        PRESENTERS.remove(player,session);
        broadcast(session,new byte[0]);
    }

    private static void state(ServerPlayer player, BlockPos pc, boolean enabled, String message) {
        PacketDistributor.sendToPlayer(player,new State(pc,enabled,message));
    }

    private static void broadcast(Session session, byte[] pixels) {
        var pos = session.wire.projector().getBlockPos();
        PacketDistributor.sendToPlayersTrackingChunk(session.level,new ChunkPos(pos),new View(pos,pixels));
    }

    private ProjectorHdmi() {}
}
