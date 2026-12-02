package dev.netlab.cyberarena;

import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Live opt-in imagery. Only one complete frame per source is retained in memory. */
final class ArenaVideo {
    static final int MAX_CAMERA = 100 * 1024;
    private static final long FRAME_TTL = TimeUnit.SECONDS.toNanos(3);
    private static final long CHUNK_TTL = TimeUnit.SECONDS.toNanos(1);
    private static final long CAMERA_IDLE = TimeUnit.SECONDS.toNanos(15);
    private static final Map<UUID, Game> games = new HashMap<>();
    private static final Map<UUID, Camera> cameras = new HashMap<>();
    private static final Map<UUID, Player> players = new HashMap<>();
    private static String scope;
    private static long revision;

    record Frame(long revision, long time, byte[] jpeg) {}
    record Player(UUID id, String name, String team) {}
    record Source(UUID id, String name, String team, boolean game, boolean camera) {}
    record View(List<Source> players, boolean canCamera) {}

    private static class Feed {
        long window = System.nanoTime();
        long lastSeen = window;
        int frames;
        int bytes;
        Frame latest;

        boolean reserve(long now, int size, int maxFrames, int maxBytes) {
            if (now - window >= TimeUnit.SECONDS.toNanos(1)) {
                window = now;
                frames = bytes = 0;
            }
            if (frames >= maxFrames || bytes + size > maxBytes) return false;
            lastSeen = now;
            frames++;
            bytes += size;
            return true;
        }

        Frame recent(long now) {
            return latest != null && now - latest.time < FRAME_TTL ? latest : null;
        }
    }

    private static final class Game extends Feed {
        int sequence;
        int received;
        long assemblyStarted;
        byte[] assembly;
    }

    private static final class Camera extends Feed {
        final UUID session = UUID.randomUUID();
        final String grant;

        Camera(String grant) { this.grant = grant; }
    }

    private ArenaVideo() {}

    static synchronized void clear() {
        scope = null;
        games.clear();
        cameras.clear();
        players.clear();
    }

    static synchronized void sync(ArenaMatchStore match, boolean updatePlayers) {
        String next = eligiblePhase(match) ? match.webToken() : null;
        if (!Objects.equals(next, scope)) {
            for (UUID id : games.keySet()) {
                var player = match.server().getPlayerList().getPlayer(id);
                if (player != null) status(player, false);
            }
            clear();
            scope = next;
            updatePlayers = true;
        }
        if (scope == null || !updatePlayers) return;
        players.clear();
        for (var player : match.server().getPlayerList().getPlayers()) {
            String team = match.teamName(player.getUUID());
            if (team != null && match.participant(player))
                players.put(player.getUUID(), new Player(player.getUUID(), player.getGameProfile().getName(), team));
        }
        for (UUID id : List.copyOf(games.keySet())) {
            if (players.containsKey(id)) continue;
            games.remove(id);
            var player = match.server().getPlayerList().getPlayer(id);
            if (player != null) status(player, false);
        }
        long now = System.nanoTime();
        cameras.entrySet().removeIf(entry -> !players.containsKey(entry.getKey()) || now - entry.getValue().lastSeen >= CAMERA_IDLE);
        for (var game : games.values()) {
            if (game.recent(now) == null) game.latest = null;
            if (game.assembly != null && now - game.assemblyStarted >= CHUNK_TTL) game.assembly = null;
        }
        for (var camera : cameras.values()) if (camera.recent(now) == null) camera.latest = null;
    }

    private static boolean eligiblePhase(ArenaMatchStore match) {
        return switch (match.state()) {
            case PREPARATION, ATTACK, PAUSED -> true;
            default -> false;
        };
    }

    static synchronized void logout(UUID player) {
        games.remove(player);
        cameras.remove(player);
        players.remove(player);
    }

    static void status(ServerPlayer player, boolean allowed) {
        if (player.connection != null && player.connection.hasChannel(ArenaVideoStatus.TYPE))
            PacketDistributor.sendToPlayer(player, new ArenaVideoStatus(allowed));
    }

    static synchronized void game(ServerPlayer player, ArenaVideoPayload message) {
        var match = ArenaMatchStore.get(player.serverLevel().getServer());
        UUID id = player.getUUID();
        if (message.bytes().length == 0 && message.offset() == 0 && message.sequence() == 0) {
            if (message.total() == 0) {
                games.remove(id);
                return;
            }
            if (message.total() == -1) {
                boolean allowed = ArenaWeb.serving(match.server()) && eligiblePhase(match)
                        && match.participant(player) && match.teamName(id) != null;
                if (allowed) {
                    sync(match, true);
                    games.computeIfAbsent(id, ignored -> new Game());
                    games.get(id).assembly = null;
                }
                status(player, allowed);
            }
            return;
        }

        Game game = games.get(id);
        if (game == null || !Objects.equals(scope, match.webToken()) || !eligiblePhase(match)) return;
        int total = message.total(), offset = message.offset();
        int length = message.bytes().length;
        if (total <= 0 || total > ArenaVideoPayload.MAX_FRAME || offset < 0 || length == 0
                || length > ArenaVideoPayload.MAX_CHUNK || offset > total - length) return;
        long now = System.nanoTime();
        if (offset == 0) {
            game.assembly = null;
            if (!game.reserve(now, total, 17, 850 * 1024)) return;
            game.sequence = message.sequence();
            game.received = 0;
            game.assemblyStarted = now;
            game.assembly = new byte[total];
        }
        var jpeg = game.assembly;
        if (jpeg == null || jpeg.length != total || message.sequence() != game.sequence || offset != game.received
                || now - game.assemblyStarted >= CHUNK_TTL) return;
        System.arraycopy(message.bytes(), 0, jpeg, offset, length);
        game.received += length;
        if (game.received == total) {
            game.assembly = null;
            if (jpegDimensions(jpeg, 1280, 720)) game.latest = new Frame(++revision, now, jpeg);
        }
    }

    static synchronized View view(String matchScope, ArenaWebAccess.Session session) {
        if (!Objects.equals(scope, matchScope)) return new View(List.of(), false);
        var sources = new ArrayList<Source>();
        long now = System.nanoTime();
        if (session.role().live()) {
            for (var player : players.values()) {
                var game = games.get(player.id);
                var camera = cameras.get(player.id);
                sources.add(new Source(player.id, player.name, player.team,
                        game != null && game.recent(now) != null, camera != null && camera.recent(now) != null));
            }
            sources.sort(java.util.Comparator.comparing(Source::team).thenComparing(Source::name).thenComparing(Source::id));
        }
        return new View(List.copyOf(sources), session.role() == ArenaWebAccess.Role.PARTICIPANT && players.containsKey(session.player()));
    }

    static synchronized Frame frame(String matchScope, UUID player, boolean camera) {
        if (!Objects.equals(scope, matchScope)) return null;
        Feed feed = camera ? cameras.get(player) : games.get(player);
        return feed == null ? null : feed.recent(System.nanoTime());
    }

    static synchronized UUID startCamera(String matchScope, UUID player, String grant) {
        if (!Objects.equals(scope, matchScope) || !players.containsKey(player)) return null;
        var camera = new Camera(grant);
        cameras.put(player, camera);
        return camera.session;
    }

    static synchronized boolean cameraSession(String matchScope, UUID player, String grant, UUID session) {
        Camera camera = cameras.get(player);
        return camera != null && Objects.equals(scope, matchScope) && camera.session.equals(session)
                && camera.grant.equals(grant) && System.nanoTime() - camera.lastSeen < CAMERA_IDLE;
    }

    static synchronized void stopCamera(String matchScope, UUID player, String grant, UUID session) {
        if (cameraSession(matchScope, player, grant, session)) cameras.remove(player);
    }

    static synchronized int camera(String matchScope, UUID player, String grant, UUID session, byte[] jpeg) {
        if (!cameraSession(matchScope, player, grant, session)) return 409;
        var camera = cameras.get(player);
        long now = System.nanoTime();
        if (!camera.reserve(now, jpeg.length, 11, 350 * 1024)) return 429;
        if (!jpegDimensions(jpeg, 854, 480)) return 400;
        camera.latest = new Frame(++revision, now, jpeg);
        return 204;
    }

    /** Inspect dimensions without decoding/compositing untrusted images on the server. */
    static boolean jpegDimensions(byte[] data, int maxWidth, int maxHeight) {
        int end = data.length - 2;
        if (end < 4 || data[0] != (byte) 0xff || data[1] != (byte) 0xd8
                || data[end] != (byte) 0xff || data[end + 1] != (byte) 0xd9) return false;
        int position = 2;
        while (position + 3 < end && data[position] == (byte) 0xff) {
            int marker = data[position + 1] & 255;
            if (marker == 0xff) { position++; continue; }
            int size = word(data, position + 2);
            if (size < 2 || position + 2 + size > end) return false;
            if (marker == 0xc0 || marker == 0xc1 || marker == 0xc2) {
                if (size < 8 || data[position + 4] != 8) return false;
                int height = word(data, position + 5), width = word(data, position + 7);
                return width > 0 && height > 0 && width <= maxWidth && height <= maxHeight;
            }
            if (marker == 0xda) return false;
            position += size + 2;
        }
        return false;
    }

    private static int word(byte[] bytes, int position) {
        return (bytes[position] & 255) << 8 | (bytes[position + 1] & 255);
    }
}
