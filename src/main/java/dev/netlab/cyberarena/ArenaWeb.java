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
import java.util.concurrent.Executors;

public final class ArenaWeb {
    private static final Gson JSON = new Gson();
    private static HttpServer http;
    private static MinecraftServer server;
    private static final ArrayDeque<Map<String, Object>> HISTORY = new ArrayDeque<>();
    private static Map<String, Object> map = Map.of();

    private ArenaWeb() {}

    public static void started(ServerStartedEvent event) {
        stop();
        int port = Integer.getInteger("netlab.ctf.webPort", 8765);
        if (port == 0) return;
        server = event.getServer();
        ArenaTelemetry.register();
        try {
            http = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 16);
            http.createContext("/", ArenaWeb::handle);
            http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            http.start();
        } catch (IOException error) {
            event.getServer().getPlayerList().broadcastSystemMessage(net.minecraft.network.chat.Component.literal("CTF web: " + error.getMessage()), false);
        }
    }

    public static void stopped(ServerStoppedEvent event) { stop(); ArenaTelemetry.reset(); }
    private static void stop() {
        if (http != null) http.stop(0);
        http = null; server = null; HISTORY.clear(); map = Map.of();
    }

    public static void tick(ServerTickEvent.Post event) {
        if (server != event.getServer() || event.getServer().getTickCount() % 20 != 0) return;
        var match = ArenaMatchStore.get(server);
        var snapshot = match.webSnapshot();
        snapshot.put("tick", server.overworld().getGameTime());
        synchronized (HISTORY) {
            HISTORY.addLast(snapshot);
            while (HISTORY.size() > 30) HISTORY.removeFirst();
        }
        if (server.getTickCount() % 100 == 0) map = buildMap(match);
    }

    private static Map<String, Object> buildMap(ArenaMatchStore match) {
        var arena = match.arena();
        if (arena == null) return Map.of();
        int width = (int) Math.min(256, arena.region().width());
        int depth = (int) Math.min(256, arena.region().depth());
        int[] heights = new int[width * depth];
        var level = server.getLevel(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, arena.dimension()));
        if (level == null) return Map.of();
        for (int z = 0; z < depth; z++) for (int x = 0; x < width; x++) {
            var pos = new BlockPos(arena.region().minX() + x, arena.cornerA().getY(), arena.region().minZ() + z);
            heights[z * width + x] = level.hasChunkAt(pos)
                    ? level.getHeight(Heightmap.Types.MOTION_BLOCKING, pos.getX(), pos.getZ()) : arena.cornerA().getY();
        }
        return Map.of("width", width, "depth", depth, "axis", arena.region().axis().name(), "heights", heights);
    }

    private static void handle(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/")) { send(exchange, 200, "text/html; charset=utf-8", PAGE); return; }
            if (server == null) { send(exchange, 503, "application/json", "{}"); return; }
            String token = query(exchange.getRequestURI().getRawQuery(), "token");
            boolean judge = java.security.MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                    ArenaMatchStore.get(server).webToken().getBytes(StandardCharsets.UTF_8));
            if ((path.equals("/api/report") || path.equals("/api/judge")) && !judge) {
                send(exchange, 401, "application/json", "{\"error\":\"judge token required\"}"); return;
            }
            Object response = switch (path) {
                case "/api/report" -> ArenaMatchStore.get(server).report();
                case "/api/judge" -> ArenaMatchStore.get(server).report();
                case "/api/snapshot" -> judge ? ArenaMatchStore.get(server).webSnapshot() : delayed();
                case "/api/map" -> map;
                case "/api/telemetry" -> judge ? ArenaTelemetry.snapshot() : Map.of();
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

    private static Map<String, Object> delayed() {
        long tick = server.overworld().getGameTime() - 100;
        Map<String, Object> selected = Map.of("phase", "DELAYED");
        synchronized (HISTORY) { for (var snapshot : HISTORY) if ((long) snapshot.get("tick") <= tick) selected = snapshot; }
        return selected;
    }

    private static String query(String query, String name) {
        if (query != null) for (String part : query.split("&")) {
            int split = part.indexOf('=');
            if (split > 0 && part.substring(0, split).equals(name)) return part.substring(split + 1);
        }
        return "";
    }

    private static void send(HttpExchange exchange, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }

    private static final String PAGE = """
            <!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'>
            <title>NetLab Cyber Arena</title><style>body{font:16px system-ui;background:#101820;color:#eef;padding:24px}pre{background:#182635;padding:16px;overflow:auto}canvas{image-rendering:pixelated;border:1px solid #678;max-width:100%}</style>
            <h1>NetLab Cyber Arena</h1><pre id=status>Загрузка…</pre><canvas id=map width=640 height=360></canvas><pre id=telemetry></pre>
            <script>
            const token=new URLSearchParams(location.search).get('token')||'';
            async function update(){const q='?token='+encodeURIComponent(token);const s=await fetch('/api/snapshot'+q).then(r=>r.json());document.querySelector('#status').textContent=JSON.stringify(s,null,2);
            if(token){const t=await fetch('/api/telemetry'+q).then(r=>r.json());document.querySelector('#telemetry').textContent=JSON.stringify(t,null,2);}
            const m=await fetch('/api/map').then(r=>r.json());if(m.width){const c=document.querySelector('#map');c.width=m.width;c.height=m.depth;const x=c.getContext('2d');for(let z=0;z<m.depth;z++)for(let i=0;i<m.width;i++){let h=m.heights[z*m.width+i];let v=Math.max(40,Math.min(220,h+100));x.fillStyle=`rgb(${v/3},${v},${v/2})`;x.fillRect(i,z,1,1);}}}
            update();setInterval(update,3000);
            </script>""";
}
