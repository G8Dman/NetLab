package dev.netlab.client.update;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

final class GitHubUpdates {
    private static final String REPO = "G8Dman/NetLab";
    private static final URI RELEASES = URI.create("https://api.github.com/repos/" + REPO + "/releases?per_page=20");
    private static final int MAX_JAR = 32 * 1024 * 1024, MAX_LIST = 2 * 1024 * 1024;
    private static final Pattern VERSION = Pattern.compile("(\\d{1,6})\\.(\\d{1,6})\\.(\\d{1,6})(-alpha)?");
    private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(8)).build();

    private GitHubUpdates() {}

    record Release(String version, String tag, String filename, String digest, long size) {
        URI url() { return URI.create("https://github.com/" + REPO + "/releases/download/" + tag + "/" + filename); }
    }

    private record Version(int major, int minor, int patch, boolean stable) implements Comparable<Version> {
        static Version parse(String text) {
            var match = VERSION.matcher(text);
            if (!match.matches()) return null;
            return new Version(Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2)),
                    Integer.parseInt(match.group(3)), match.group(4) == null);
        }
        @Override public int compareTo(Version other) {
            int order = Integer.compare(major, other.major);
            if (order == 0) order = Integer.compare(minor, other.minor);
            if (order == 0) order = Integer.compare(patch, other.patch);
            return order == 0 ? Boolean.compare(stable, other.stable) : order;
        }
    }

    static Optional<Release> check(String current, String minecraft) throws IOException, InterruptedException {
        var request = request(RELEASES).header("Accept","application/vnd.github+json").build();
        var reply = HTTP.send(request,HttpResponse.BodyHandlers.ofInputStream());
        try (var body = reply.body()) {
            if (reply.statusCode() != 200) throw new IOException("GitHub HTTP " + reply.statusCode());
            byte[] json = body.readNBytes(MAX_LIST + 1);
            if (json.length > MAX_LIST) throw new IOException("Список релизов превышает лимит");
            return select(new String(json,StandardCharsets.UTF_8),current,minecraft);
        }
    }

    static Optional<Release> select(String json, String current, String minecraft) {
        String prefix = "netlab-mc" + minecraft + "-v";
        Version newest = Version.parse(current);
        if (newest == null) return Optional.empty();
        Release best = null;
        for (JsonElement element : JsonParser.parseString(json).getAsJsonArray()) {
            var release = element.getAsJsonObject();
            if (release.get("draft").getAsBoolean()) continue;
            String tag = release.get("tag_name").getAsString();
            if (!tag.startsWith(prefix)) continue;
            String text = tag.substring(prefix.length());
            Version version = Version.parse(text);
            if (version == null || version.compareTo(newest) <= 0) continue;
            String filename = "netlab-" + text + ".jar";
            for (JsonElement entry : release.getAsJsonArray("assets")) {
                var asset = entry.getAsJsonObject();
                if (!filename.equals(asset.get("name").getAsString()) || !asset.has("digest") || asset.get("digest").isJsonNull()) continue;
                String digest = asset.get("digest").getAsString();
                long size = asset.get("size").getAsLong();
                if (!digest.matches("sha256:[a-f0-9]{64}") || size < 1 || size > MAX_JAR) continue;
                best = new Release(text,tag,filename,digest.substring(7),size);
                newest = version;
                break;
            }
        }
        return Optional.ofNullable(best);
    }

    private static HttpRequest.Builder request(URI uri) {
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).header("User-Agent","NetLab Minecraft");
    }

    static void download(Release release, Path file, String minecraft) throws Exception {
        var response = HTTP.send(request(release.url()).build(),HttpResponse.BodyHandlers.ofInputStream());
        byte[] bytes;
        try(var body=response.body()){
            if (response.statusCode() != 200) throw new IOException("Релиз недоступен");
            bytes=body.readNBytes((int)release.size()+1);
        }
        if (bytes.length != release.size()) throw new IOException("Скачан неполный релиз");
        var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        if (!hash.equals(release.digest())) throw new IOException("SHA-256 файла не совпадает с релизом GitHub");
        Files.write(file,bytes);
        if (!unified(file,release.version(),minecraft)) throw new IOException("В релизе нет совместимого JAR NetLab");
    }

    static boolean unified(Path file, String version, String minecraft) throws IOException {
        try (var jar = new JarFile(file.toFile())) {
            var manifest = jar.getManifest();
            if (manifest == null) return false;
            var values = manifest.getMainAttributes();
            return "unified-v1".equals(values.getValue("NetLab-Distribution"))
                    && version.equals(values.getValue("NetLab-Version")) && minecraft.equals(values.getValue("NetLab-Minecraft"))
                    && jar.getJarEntry("META-INF/neoforge.mods.toml") != null
                    && jar.getJarEntry("dev/netlab/client/update/UpdateInstaller.class") != null;
        }
    }
}
