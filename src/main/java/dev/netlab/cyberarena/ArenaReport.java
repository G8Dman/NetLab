package dev.netlab.cyberarena;

import com.google.gson.GsonBuilder;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

final class ArenaReport {
    private static final com.google.gson.Gson JSON = new GsonBuilder().setPrettyPrinting().create();

    private ArenaReport() {}

    static Path export(ArenaMatchStore match) {
        var id = java.util.UUID.fromString(match.matchId());
        var folder = match.server().getWorldPath(LevelResource.ROOT).resolve("netlab-ctf-reports");
        var report = match.report();
        var scores = Map.copyOf(match.scores());
        CompletableFuture.runAsync(() -> {
            try {
                Files.createDirectories(folder);
                String json = JSON.toJson(report);
                var csv = new StringBuilder("team,score\r\n");
                scores.forEach((team, score) -> csv.append(csvCell(team)).append(',').append(score).append("\r\n"));
                write(folder.resolve(id + ".json"), json);
                write(folder.resolve(id + ".csv"), csv.toString());
                write(folder.resolve(id + ".html"), "<!doctype html><meta charset=utf-8>"
                        + "<title>NetLab Cyber Arena</title><h1>NetLab Cyber Arena</h1><pre>"
                        + json.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") + "</pre>");
            } catch (IOException error) {
                com.mojang.logging.LogUtils.getLogger().error("Could not export Cyber Arena report {}", id, error);
            }
        });
        return folder.resolve(id.toString());
    }

    private static String csvCell(String text) {
        if (!text.isEmpty() && "=+-@".indexOf(text.charAt(0)) >= 0) text = "'" + text;
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }

    private static void write(Path file, String text) throws IOException {
        Path temp = Files.createTempFile(file.getParent(), ".netlab-report-", ".tmp");
        try {
            Files.writeString(temp, text);
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
