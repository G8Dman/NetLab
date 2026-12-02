package dev.netlab.cyberarena;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;

final class ArenaVideoHttp {
    private static final String PREFIX = "/api/video";
    private static final String CAMERA = PREFIX + "/camera";
    private static final Semaphore REQUESTS = new Semaphore(32);
    private static final Semaphore UPLOADS = new Semaphore(12);

    private ArenaVideoHttp() {}

    static boolean handles(String path) { return path.equals(PREFIX) || path.startsWith(PREFIX + "/"); }

    static void handle(HttpExchange exchange, String path) throws IOException {
        boolean upload = exchange.getRequestMethod().equals("POST");
        var limit = upload ? UPLOADS : REQUESTS;
        if (!limit.tryAcquire()) {
            empty(exchange, 429);
            return;
        }
        try {
            var access = ArenaWeb.videoAccess(exchange);
            if (access == null) { empty(exchange, 503); return; }
            switch (exchange.getRequestMethod()) {
                case "GET" -> get(exchange, path, access);
                case "POST" -> post(exchange, path, access);
                default -> {
                    exchange.getResponseHeaders().set("Allow", "GET, POST");
                    empty(exchange, 405);
                }
            }
        } finally {
            limit.release();
            exchange.close();
        }
    }

    private static void get(HttpExchange exchange, String path, ArenaWeb.VideoAccess access) throws IOException {
        if (path.equals(PREFIX)) {
            if (!ArenaWeb.bearer(exchange).isEmpty() && !access.session().authenticated()) {
                empty(exchange, 401);
                return;
            }
            ArenaWeb.sendJson(exchange, 200, ArenaVideo.view(access.scope(), access.session()));
            return;
        }
        if (!access.session().role().live()) {
            empty(exchange, access.session().authenticated() ? 403 : 401);
            return;
        }
        String[] parts = path.substring(PREFIX.length() + 1).split("/", -1);
        UUID id = parts.length == 2 ? uuid(parts[0]).orElse(null) : null;
        if (id == null || !parts[1].equals("game") && !parts[1].equals("camera")) { empty(exchange, 404); return; }
        var image = ArenaVideo.frame(access.scope(), id, parts[1].equals("camera"));
        if (image == null) { empty(exchange, 204); return; }
        String tag = "\"ctf-video-" + image.revision() + "\"";
        exchange.getResponseHeaders().set("ETag", tag);
        if (tag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) { empty(exchange, 304); return; }
        ArenaWeb.sendBytes(exchange, 200, "image/jpeg", image.jpeg());
    }

    private static void post(HttpExchange exchange, String path, ArenaWeb.VideoAccess access) throws IOException {
        if (access.session().role() != ArenaWebAccess.Role.PARTICIPANT || !ArenaWeb.sameOrigin(exchange)) {
            empty(exchange, access.session().authenticated() ? 403 : 401);
            return;
        }
        boolean start = path.equals(CAMERA + "/start"), stop = path.equals(CAMERA + "/stop");
        if (!start && !stop && !path.equals(CAMERA)) { empty(exchange, 404); return; }
        int size = contentLength(exchange);
        if (start || stop) {
            if (size != 0) { empty(exchange, 400); return; }
        } else {
            if (size <= 0 || size > ArenaVideo.MAX_CAMERA) { empty(exchange, 413); return; }
            String type = exchange.getRequestHeaders().getFirst("Content-Type");
            if (!"image/jpeg".equals(type) && !"application/octet-stream".equals(type)) { empty(exchange, 415); return; }
        }
        UUID player = access.session().player();
        String grant = ArenaWebAccess.digest(ArenaWeb.bearer(exchange));
        if (start) {
            if (!access.equals(ArenaWeb.videoAccess(exchange))) { empty(exchange, 403); return; }
            UUID key = ArenaVideo.startCamera(access.scope(), player, grant);
            if (key == null) { empty(exchange, 409); return; }
            ArenaWeb.sendJson(exchange, 200, Map.of("session", key));
            return;
        }
        UUID key = uuid(exchange.getRequestHeaders().getFirst("X-NetLab-Video-Session")).orElse(null);
        if (stop) {
            ArenaVideo.stopCamera(access.scope(), player, grant, key);
            empty(exchange, 204);
            return;
        }
        if (!ArenaVideo.cameraSession(access.scope(), player, grant, key)) { empty(exchange, 409); return; }
        byte[] jpeg = exchange.getRequestBody().readNBytes(size);
        if (jpeg.length != size) { empty(exchange, 400); return; }
        if (!access.equals(ArenaWeb.videoAccess(exchange))) { empty(exchange, 403); return; }
        empty(exchange, ArenaVideo.camera(access.scope(), player, grant, key, jpeg));
    }

    private static int contentLength(HttpExchange exchange) {
        var headers = exchange.getRequestHeaders();
        if (headers.containsKey("Transfer-Encoding")) return -1;
        String size = headers.getFirst("Content-Length");
        if (size == null) return 0;
        return size.matches("[0-9]{1,6}") ? Integer.parseInt(size) : -1;
    }

    private static Optional<UUID> uuid(String value) {
        if (value == null || value.length() != 36) return Optional.empty();
        try { return Optional.of(UUID.fromString(value)); }
        catch (IllegalArgumentException ignored) { return Optional.empty(); }
    }

    private static void empty(HttpExchange exchange, int status) throws IOException {
        ArenaWeb.responseHeaders(exchange);
        exchange.sendResponseHeaders(status, -1);
    }
}
