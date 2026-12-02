package dev.netlab.client.update;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;

public final class UpdateRuntimeCheck {
    private static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
    }

    private static String release(String version, String minecraft, String digest) {
        return """
                {"draft":false,"tag_name":"netlab-mc%s-v%s","assets":[
                  {"name":"netlab-%s.jar","digest":"%s","size":1024}
                ]}
                """.formatted(minecraft,version,version,digest);
    }

    public static void main(String[] args) throws Exception {
        Path artifact = Path.of(args[0]);
        String releaseVersion;
        try (var jar = new java.util.jar.JarFile(artifact.toFile())) {
            releaseVersion = jar.getManifest().getMainAttributes().getValue("NetLab-Version");
        }
        check(releaseVersion != null && !releaseVersion.isBlank(), "release version exists in the JAR manifest");
        if (args.length > 1) check(releaseVersion.equals(args[1]), "packaged JAR has the expected release version");
        String digest="sha256:"+"1".repeat(64), minecraft="1.21.1";
        String releases="["+String.join(",",release("0.27.0-alpha",minecraft,digest),
                release("0.27.0",minecraft,digest),release("0.29.0","1.21.2",digest),
                release("0.30.0",minecraft,"no-digest"))+"]";
        var offer=GitHubUpdates.select(releases,"0.26.0-alpha",minecraft).orElseThrow();
        check(offer.version().equals("0.27.0"),"pick newest compatible release with the authenticated digest");
        check(GitHubUpdates.select(releases,"0.27.0",minecraft).isEmpty(),"never downgrade");
        var root=Files.createTempDirectory("netlab-updater-test-");
        try{
            var current=root.resolve("netlab.jar");
            var staged=root.resolve("new.pending");
            var backup=root.resolve("old.jar.bak");
            Files.writeString(current,"previous");
            byte[] newer=Files.readAllBytes(artifact);
            Files.write(staged,newer);
            check(GitHubUpdates.unified(staged,releaseVersion,minecraft),"packaged JAR declares the version and Minecraft target");
            try{
                UpdateInstaller.replace(current,staged,backup,"0".repeat(64));
                throw new AssertionError("bad checksum accepted");
            }catch(java.io.IOException expected){
                check(Files.readString(current).equals("previous")&&!Files.exists(backup),"bad download leaves the installed mod intact");
            }
            var proc=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-cp",
                    System.getProperty("java.class.path"),UpdateInstaller.class.getName(),"0",current.toString(),staged.toString(),
                    backup.toString(),HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(newer)))
                    .inheritIO().start();
            check(proc.waitFor(30,TimeUnit.SECONDS)&&proc.exitValue()==0,"installer subprocess exits successfully");
            check(GitHubUpdates.unified(current,releaseVersion,minecraft)&&Files.readString(backup).equals("previous")
                    &&!Files.exists(staged),"one atomic replacement and a restorable backup");
        }finally{
            try(var paths=Files.walk(root)){for(var path:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(path);}
        }
        System.out.println("Updater release selection, validation, installer and rollback checks passed.");
    }
}
