package dev.netlab.client.update;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;

/** This entry point runs outside Minecraft using only the JDK. */
public final class UpdateInstaller {
    public static void main(String[] args) throws Exception {
        var game = ProcessHandle.of(Long.parseLong(args[0]));
        if (game.isPresent()) game.get().onExit().get(2,TimeUnit.MINUTES);
        Path current = Path.of(args[1]), staged = Path.of(args[2]), backup = Path.of(args[3]);
        replace(current,staged,backup,args[4]);
        System.out.println("NetLab update installed. Previous JAR: "+backup);
    }

    static void replace(Path current, Path staged, Path backup, String digest) throws Exception {
        if (!Files.isRegularFile(current) || Files.isSymbolicLink(current) || Files.exists(backup))
            throw new IOException("The mod directory changed during the update");
        if (Files.size(staged) > 32 * 1024 * 1024) throw new IOException("Asset exceeds the file limit");
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(staged)));
        if (!hash.equals(digest)) throw new IOException("Changed download");
        Files.copy(current,backup);
        // Keep the launcher-registered path and swap its contents in a single filesystem operation.
        Files.move(staged,current,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }

    private UpdateInstaller() {}
}
