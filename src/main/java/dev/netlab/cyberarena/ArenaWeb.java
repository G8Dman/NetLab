package dev.netlab.cyberarena;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class ArenaWeb {
    private static final Gson JSON = new Gson();
    private static HttpServer http;
    private static final String HTTPS_ORIGIN = httpsOrigin(System.getProperty("netlab.ctf.webOrigin", ""));
    private static volatile MinecraftServer server;
    private static final int DELAY_TICKS = Math.clamp(Integer.getInteger("netlab.ctf.webDelaySeconds", 5), 1, 120) * 20;
    private record Sample(long tick, Map<String, Object> status, Map<String, Object> map) {}
    private record Frame(Sample live, Sample delayed, Map<String, Object> judgeMap,
                         Map<String, Object> topology, Map<String, Object> report,
                         String token, Map<UUID, String> roster, Map<String, Object> config) {}
    private static final Semaphore ADMIN_REQUEST = new Semaphore(1);
    private static long apiWindow;
    private static int apiRequests;
    private static final ArrayDeque<Sample> HISTORY = new ArrayDeque<>();
    private static volatile Frame frame;
    private static ArenaMaps.ArenaMap cachedArena;
    private static Map<String, Object> spectatorMap = Map.of();
    private static long mapVersion;
    private static final Map<String, Asset> ASSETS = Map.of(
            "/", asset("index.html", "text/html; charset=utf-8"),
            "/arena.css", asset("arena.css", "text/css; charset=utf-8"),
            "/arena.js", asset("arena.js", "text/javascript; charset=utf-8"));
    private record Asset(String mediaType, String text) {}

    private ArenaWeb() {}

    public static void started(ServerStartedEvent event) {
        stop();
        int port = Integer.getInteger("netlab.ctf.webPort", 8765);
        if (port == 0) return;
        server = event.getServer();
        ArenaTelemetry.register();
        publish(true);
        try {
            http = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 16);
            http.createContext("/", ArenaWeb::handle);
            http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            http.start();
        } catch (IOException error) {
            event.getServer().getPlayerList().broadcastSystemMessage(net.minecraft.network.chat.Component.literal("CTF web: " + error.getMessage()), false);
        }
    }

    public static void playerLogout(net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer) ArenaVideo.logout(event.getEntity().getUUID());
    }

    static boolean serving(MinecraftServer source) { return server == source && http != null; }

    public static void stopped(ServerStoppedEvent event) { stop(); ArenaTelemetry.reset(); }
    private static void stop() {
        if (http != null) http.stop(0);
        http = null; server = null; HISTORY.clear(); frame = null;
        ArenaWebAccess.clear();
        ArenaVideo.clear();
        cachedArena = null;
        spectatorMap = Map.of();
    }

    public static void tick(ServerTickEvent.Post event) {
        if (!serving(event.getServer())) return;
        var match = ArenaMatchStore.get(event.getServer());
        ArenaVideo.sync(match, false);
        if (event.getServer().getTickCount() % 20 == 0) publish(server.getTickCount() % 100 == 0);
    }

    static void refreshAccess(MinecraftServer source) {
        if (server == source) publish(false);
    }

    private static void publish(boolean refreshMap) {
        var match = ArenaMatchStore.get(server);
        ArenaVideo.sync(match, true);
        long tick = server.getTickCount();
        var current = frame;
        var arena = match.arena();
        boolean arenaChanged = !Objects.equals(arena, cachedArena);
        if (arenaChanged) {
            cachedArena = arena;
            spectatorMap = Map.of();
        }
        var judgeMap = refreshMap || current == null || arenaChanged
                ? buildMap(match, arenaChanged || current == null ? Map.of() : current.judgeMap) : current.judgeMap;
        if (!match.active() && !match.terrainBusy()) spectatorMap = judgeMap;
        var live = new Sample(tick, match.webSnapshot(), spectatorMap);
        if (!HISTORY.isEmpty() && HISTORY.getLast().tick == tick) HISTORY.removeLast();
        HISTORY.addLast(live);
        Sample delayed = current == null
                ? new Sample(0, Map.of("phase", "DELAYED"), Map.of()) : current.delayed;
        while (!HISTORY.isEmpty() && HISTORY.getFirst().tick <= tick - DELAY_TICKS)
            delayed = HISTORY.removeFirst();
        boolean topologyChanged = current == null || arenaChanged || !current.token.equals(match.webToken())
                || !Objects.equals(current.live.status.get("phase"), live.status.get("phase"));
        var topology = topologyChanged || tick % 40 == 0 ? ArenaWebTopology.snapshot(match) : current.topology;
        frame = new Frame(live, delayed, judgeMap, topology, match.report(),
                match.webToken(), match.webRoster(), ArenaWebConfig.snapshot(match));
    }

    private static Map<String, Object> buildMap(ArenaMatchStore match, Map<String, Object> previous) {
        var arena = match.arena();
        if (arena == null) return Map.of();
        var region = arena.region();
        int step = (int) Math.ceilDiv(Math.max(region.width(), region.depth()), 256L);
        int width = (int) Math.ceilDiv(region.width(), step);
        int depth = (int) Math.ceilDiv(region.depth(), step);
        int[] heights = new int[width * depth];
        int[] colors = new int[heights.length];
        var level = server.getLevel(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, arena.dimension()));
        if (level == null) return Map.of();
        var chunks = new java.util.HashMap<Long, java.util.Optional<net.minecraft.world.level.chunk.LevelChunk>>();
        int minY = arena.cornerA().getY();
        int maxY = arena.cornerB().getY();
        for (int z = 0; z < depth; z++) for (int x = 0; x < width; x++) {
            int worldX = region.minX() + x * step;
            int worldZ = region.minZ() + z * step;
            int chunkX = worldX >> 4;
            int chunkZ = worldZ >> 4;
            var chunk = chunks.computeIfAbsent(net.minecraft.world.level.ChunkPos.asLong(chunkX, chunkZ),
                    key -> java.util.Optional.ofNullable(level.getChunkSource().getChunkNow(chunkX, chunkZ)));
            int i = z * width + x;
            heights[i] = minY;
            if (chunk.isEmpty()) continue;
            int surface = chunk.get().getHeight(Heightmap.Types.WORLD_SURFACE, worldX, worldZ);
            int y = Math.clamp(surface, minY, maxY);
            var pos = new BlockPos(worldX, y, worldZ);
            heights[i] = y;
            colors[i] = chunk.get().getBlockState(pos).getMapColor(level, pos).col;
        }
        if (previous.get("heights") instanceof int[] lastHeights
                && previous.get("colors") instanceof int[] lastColors
                && java.util.Arrays.equals(lastHeights, heights) && java.util.Arrays.equals(lastColors, colors))
            return previous;
        boolean splitX = region.axis() == ArenaRegion.Axis.X;
        double split = (splitX ? region.width() : region.depth()) / 2L;
        return Map.of("width", width, "depth", depth, "axis", region.axis().name(), "heights", heights,
                "colors", colors, "originX", region.minX(), "originZ", region.minZ(), "step", step, "split", split,
                "version", ++mapVersion);
    }

    private static Asset asset(String filename, String mediaType) {
        try (var stream = ArenaWeb.class.getResourceAsStream("/assets/netlab/cyberarena/" + filename)) {
            if (stream == null) throw new IOException("Missing Cyber Arena resource " + filename);
            return new Asset(mediaType, new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    private static void handle(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            if (path.startsWith("/api/") && !reserveApiRequest()) {
                exchange.getResponseHeaders().set("Retry-After", "1");
                adminReply(exchange, 429, "Слишком много запросов");
                return;
            }
            if (ArenaVideoHttp.handles(path)) {
                ArenaVideoHttp.handle(exchange, path);
                return;
            }
            if (path.startsWith("/api/admin/")) {
                admin(exchange, path.substring("/api/admin/".length()));
                return;
            }
            if (!exchange.getRequestMethod().equals("GET")) {
                exchange.getResponseHeaders().set("Allow", "GET");
                send(exchange, 405, "application/json", "{\"error\":\"GET required\"}");
                return;
            }
            var asset = ASSETS.get(path);
            if (asset != null) { send(exchange, 200, asset.mediaType, asset.text); return; }
            Frame snapshot = frame;
            if (snapshot == null) { send(exchange, 503, "application/json", "{}"); return; }
            var session = ArenaWebAccess.resolve(bearer(exchange), query(exchange.getRequestURI().getRawQuery(), "token"),
                    snapshot.token, snapshot.roster);
            boolean judge = session.role().live();
            if ((path.equals("/api/report") || path.equals("/api/judge") || path.equals("/api/telemetry")
                    || path.equals("/api/topology") || path.equals("/api/events")) && !judge) {
                send(exchange, 401, "application/json", "{\"error\":\"judge token required\"}"); return;
            }
            if (path.equals("/api/map")) {
                var terrain = judge ? snapshot.judgeMap : snapshot.delayed.map;
                String tag = "\"ctf-terrain-" + terrain.getOrDefault("version", 0) + "\"";
                exchange.getResponseHeaders().set("ETag", tag);
                if (tag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
                    exchange.getResponseHeaders().set("Cache-Control", "no-store");
                    exchange.sendResponseHeaders(304, -1);
                    exchange.close();
                } else send(exchange, 200, "application/json; charset=utf-8", JSON.toJson(terrain));
                return;
            }
            Object response = switch (path) {
                case "/api/session" -> Map.of("role", session.role().id(), "team", session.team());
                case "/api/report", "/api/judge" -> snapshot.report;
                case "/api/snapshot" -> (judge ? snapshot.live : snapshot.delayed).status;
                case "/api/topology" -> snapshot.topology;
                case "/api/events" -> snapshot.report.get("events");
                case "/api/telemetry" -> snapshot.report.get("telemetry");
                default -> null;
            };
            if (response == null) send(exchange, 404, "application/json", "{\"error\":\"not found\"}");
            else {
                if (path.equals("/api/report")) exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=netlab-ctf-report.json");
                send(exchange, 200, "application/json; charset=utf-8", JSON.toJson(response));
            }
        } catch (RuntimeException error) {
            send(exchange, 400, "application/json", "{\"error\":\"bad request\"}");
        }
    }

    private static synchronized boolean reserveApiRequest() {
        long now = System.nanoTime();
        if (now - apiWindow >= TimeUnit.SECONDS.toNanos(1) || apiRequests == 0) {
            apiWindow = now;
            apiRequests = 0;
        }
        if (apiRequests >= 256) return false;
        apiRequests++;
        return true;
    }

    private enum AdminAction {
        START, PAUSE, RESUME, NEXT, STOP, RESET, EXPORT;

        static AdminAction from(String input) {
            for (var action : values())
                if (action.name().toLowerCase(java.util.Locale.ROOT).equals(input)) return action;
            return null;
        }

        String apply(ArenaMatchStore match) {
            switch (this) {
                case START -> match.start();
                case PAUSE -> match.pause();
                case RESUME -> match.resume();
                case NEXT -> match.next();
                case STOP -> match.stop();
                case RESET -> match.reset();
                case EXPORT -> { return match.export(); }
            }
            return match.status();
        }
    }

    private record AdminReply(int status, String message) {}

    private static void admin(HttpExchange exchange, String name) throws IOException {
        boolean config = name.equals("config");
        boolean readConfig = config && exchange.getRequestMethod().equals("GET");
        if (!readConfig && !exchange.getRequestMethod().equals("POST")) {
            exchange.getResponseHeaders().set("Allow", config ? "GET, POST" : "POST");
            adminReply(exchange, 405, "Для управления матчем требуется POST");
            return;
        }
        var target = server;
        var snapshot = frame;
        if (target == null || snapshot == null) {
            adminReply(exchange, 503, "Сервер недоступен");
            return;
        }
        String credential = bearer(exchange);
        var session = ArenaWebAccess.resolve(credential, "", snapshot.token, snapshot.roster);
        if (session.role() != ArenaWebAccess.Role.ADMINISTRATOR) {
            adminReply(exchange, session.authenticated() ? 403 : 401, "Требуется доступ администратора");
            return;
        }
        if (!sameOrigin(exchange)) {
            adminReply(exchange, 403, "Источник запроса не совпадает с адресом панели");
            return;
        }
        if (readConfig) {
            send(exchange, 200, "application/json; charset=utf-8", JSON.toJson(snapshot.config));
            return;
        }
        var action = AdminAction.from(name);
        if (!config && action == null) {
            adminReply(exchange, 404, "Действие не найдено");
            return;
        }
        var headers = exchange.getRequestHeaders();
        String length = headers.getFirst("Content-Length");
        if (!config && (headers.containsKey("Transfer-Encoding") || length != null && !length.equals("0"))) {
            adminReply(exchange, 400, "Команда управления не принимает тело запроса");
            return;
        }
        if (!ADMIN_REQUEST.tryAcquire()) {
            adminReply(exchange, 429, "Дождись завершения текущей команды");
            return;
        }
        try {
            java.util.function.Consumer<ArenaMatchStore> change;
            try {
                change = config ? ArenaWebConfig.parse(readConfigBody(exchange, length)) : null;
            } catch (com.google.gson.JsonParseException | IllegalArgumentException error) {
                adminReply(exchange, 400, error instanceof IllegalArgumentException ? error.getMessage() : "Некорректный JSON");
                return;
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            var task = target.submit(() -> {
                if (server != target || System.nanoTime() - deadline >= 0)
                    return new AdminReply(503, "Сервер не успел принять команду");
                var match = ArenaMatchStore.get(target);
                if (ArenaWebAccess.resolve(credential, "", match.webToken(), Map.of()).role() != ArenaWebAccess.Role.ADMINISTRATOR)
                    return new AdminReply(403, "Доступ отозван");
                try {
                    String result;
                    if (change == null) result = action.apply(match);
                    else {
                        String scope = match.webToken();
                        change.accept(match);
                        if (!scope.equals(match.webToken()))
                            ArenaWebAccess.carryAdministrator(credential, scope, match.webToken());
                        result = "Настройки сохранены";
                    }
                    refreshAccess(target);
                    return new AdminReply(200, result);
                } catch (IllegalArgumentException | IllegalStateException error) {
                    return new AdminReply(409, error.getMessage());
                }
            });
            try {
                var result = task.get(5, TimeUnit.SECONDS);
                adminReply(exchange, result.status, result.message);
            } catch (TimeoutException error) {
                adminReply(exchange, 503, "Ответ задержан. Проверь состояние матча перед повтором.");
            } catch (java.util.concurrent.ExecutionException error) {
                adminReply(exchange, 500, "Ошибка при выполнении команды матча");
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                adminReply(exchange, 503, "Ожидание команды прервано");
            }
        } finally {
            ADMIN_REQUEST.release();
        }
    }

    private static String readConfigBody(HttpExchange exchange, String length) throws IOException {
        var headers = exchange.getRequestHeaders();
        String type = headers.getFirst("Content-Type");
        if (type == null || !type.split(";", 2)[0].trim().equalsIgnoreCase("application/json"))
            throw new IllegalArgumentException("Ожидается Content-Type application/json");
        if (headers.containsKey("Transfer-Encoding") || length == null || !length.matches("[1-9][0-9]{0,3}"))
            throw new IllegalArgumentException("Ожидается тело JSON до 4096 байт");
        int size = Integer.parseInt(length);
        if (size > 4096) throw new IllegalArgumentException("Ожидается тело JSON до 4096 байт");
        byte[] body = exchange.getRequestBody().readNBytes(size);
        if (body.length != size) throw new IllegalArgumentException("Неполное тело запроса");
        return new String(body, StandardCharsets.UTF_8);
    }

    record VideoAccess(String scope, ArenaWebAccess.Session session) {}

    static VideoAccess videoAccess(HttpExchange exchange) {
        Frame snapshot = frame;
        if (snapshot == null) return null;
        return new VideoAccess(snapshot.token, ArenaWebAccess.resolve(bearer(exchange), "", snapshot.token, snapshot.roster));
    }

    private static String httpsOrigin(String value) {
        try {
            var url = java.net.URI.create(value);
            if ("https".equals(url.getScheme()) && url.getHost() != null && url.getUserInfo() == null
                    && url.getRawPath().isEmpty() && url.getRawQuery() == null && url.getRawFragment() == null)
                return value;
        } catch (IllegalArgumentException ignored) {}
        return "";
    }

    static String baseUrl(int port) {
        return HTTPS_ORIGIN.isEmpty() ? "http://127.0.0.1:" + port : HTTPS_ORIGIN;
    }

    static boolean sameOrigin(HttpExchange exchange) {
        var headers = exchange.getRequestHeaders();
        String site = headers.getFirst("Sec-Fetch-Site");
        if ("cross-site".equals(site)) return false;
        String origin = headers.getFirst("Origin");
        if (origin == null || !HTTPS_ORIGIN.isEmpty() && HTTPS_ORIGIN.equals(origin)) return true;
        try {
            var uri = java.net.URI.create(origin);
            String host = uri.getHost();
            return "http".equals(uri.getScheme()) && ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host))
                    && (uri.getPort() < 0 ? 80 : uri.getPort()) == exchange.getLocalAddress().getPort()
                    && uri.getRawUserInfo() == null && uri.getRawPath().isEmpty()
                    && uri.getRawQuery() == null && uri.getRawFragment() == null;
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    static String bearer(HttpExchange exchange) {
        String value = exchange.getRequestHeaders().getFirst("Authorization");
        return value != null && value.startsWith("Bearer ") && value.length() <= 80 ? value.substring(7) : "";
    }

    private static void adminReply(HttpExchange exchange, int status, String message) throws IOException {
        send(exchange, status, "application/json; charset=utf-8", JSON.toJson(Map.of("message", Objects.toString(message, ""))));
    }

    private static String query(String query, String name) {
        if (query != null) for (String part : query.split("&")) {
            int split = part.indexOf('=');
            if (split > 0 && part.substring(0, split).equals(name)) return part.substring(split + 1);
        }
        return "";
    }

    static void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        send(exchange, status, "application/json; charset=utf-8", JSON.toJson(body));
    }

    private static void send(HttpExchange exchange, int status, String type, String body) throws IOException {
        sendBytes(exchange, status, type, body.getBytes(StandardCharsets.UTF_8));
    }

    static void responseHeaders(HttpExchange exchange) {
        var headers = exchange.getResponseHeaders();
        headers.set("Cache-Control", "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("Permissions-Policy", "camera=(self), microphone=()");
        headers.set("Content-Security-Policy", "default-src 'self'; img-src 'self' blob:; base-uri 'none'; frame-ancestors 'none'");
    }

    static void sendBytes(HttpExchange exchange, int status, String type, byte[] bytes) throws IOException {
        responseHeaders(exchange);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }
}
