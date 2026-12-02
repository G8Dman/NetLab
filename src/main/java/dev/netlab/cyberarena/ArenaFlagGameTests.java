package dev.netlab.cyberarena;

import com.mojang.authlib.GameProfile;
import dev.netlab.DeviceEntity;
import dev.netlab.NetLab;
import dev.netlab.PowerGeometry;
import dev.netlab.PowerSystem;
import dev.netlab.core.Hardware;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.UUID;

@GameTestHolder(NetLab.ID)
@PrefixGameTestTemplate(false)
public final class ArenaFlagGameTests {
    private ArenaFlagGameTests() {}

    @GameTest(template = "empty", timeoutTicks = 900)
    public static void physicalFlagSubmission(GameTestHelper h) {
        h.runAfterDelay(25, () -> setup(h));
    }

    private static void setup(GameTestHelper h) {
        var level = h.getLevel();
        var origin = h.absolutePos(new BlockPos(2, 1, 2));
        int x = Math.floorDiv(origin.getX(), 16) * 16;
        int z = Math.floorDiv(origin.getZ(), 16) * 16;
        int y = origin.getY() + 12;
        var min = new BlockPos(x + 2, y - 1, z + 2);
        var max = new BlockPos(x + 13, y + 2, z + 10);
        var central = new BlockPos(x + 1, y, z + 4);
        var redSpawn = new BlockPos(x + 4, y, z + 5);
        var blueSpawn = new BlockPos(x + 10, y, z + 5);
        var redSubmit = redSpawn.south();
        var blueSubmit = blueSpawn.south();
        var levelReturn = central.south(2);
        var match = ArenaMatchStore.get(level.getServer());

        for (var pos : BlockPos.betweenClosed(min, max.atY(y - 1)))
            level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(levelReturn.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(levelReturn.south().below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(central, NetLab.CTF_CENTRAL_SERVER.get().defaultBlockState());
        level.setBlockAndUpdate(redSubmit, NetLab.CTF_TEAM_SERVER.get().defaultBlockState());
        level.setBlockAndUpdate(blueSubmit, NetLab.CTF_TEAM_SERVER.get().defaultBlockState());

        var redAccess = place(h, redSpawn.north(), false, "10.0.0.1");
        var redSwitch = place(h, redSpawn.north(2), true, "");
        var redService = place(h, redSpawn.north(3), false, "10.0.0.2");
        var blueAccess = place(h, blueSpawn.north(), false, "10.0.0.3");
        var blueSwitch = place(h, blueSpawn.north(2), true, "");
        var blueService = place(h, blueSpawn.north(3), false, "10.0.0.4");
        var outside = place(h, central.north(2), false, "10.0.0.99");
        link(redAccess, 0, redSwitch, 0);
        link(redService, 0, redSwitch, 1);
        link(blueAccess, 0, blueSwitch, 0);
        link(blueService, 0, blueSwitch, 1);
        link(redSwitch, 2, blueSwitch, 2);
        var centralHost = (DeviceEntity) level.getBlockEntity(central);
        for (int port : new int[]{0, 128}) {
            var hit = new BlockHitResult(dev.netlab.CableGeometry.worldPort(centralHost, port), Direction.NORTH, central, false);
            require(dev.netlab.CableGeometry.clickedPort(centralHost, hit) == port, "each central front socket selects its own interface");
        }
        link(centralHost, 0, redSwitch, 3);
        link(centralHost, 128, blueSwitch, 3);
        redSwitch.device.ports.add(new dev.netlab.core.Device.Port(true));
        link(redSwitch, redSwitch.device.ports.size() - 1, outside, 0);
        power(h, redSwitch, redSpawn.south(3));
        power(h, blueSwitch, blueSpawn.south(3));

        var red = join(h, "TestRed");
        var blue = join(h, "TestBlue");
        var red2 = join(h, "TestRed2");
        var red3 = join(h, "TestRed3");
        var blue2 = join(h, "TestBlue2");
        var blue3 = join(h, "TestBlue3");
        match.create("PhysicalCTF", ArenaMaps.ArenaMap.of(
                "physicalctf", level.dimension().location(), min, max, ArenaRegion.Axis.X));
        match.teamCreate("Red");
        match.teamCreate("Blue");
        match.size(3);
        match.equipment(net.minecraft.resources.ResourceLocation.parse("netlab:crossover_cable"), false);
        match.equipment(net.minecraft.resources.ResourceLocation.parse("netlab:laptop"), false);
        match.points("network", 120);
        match.slaInterval(5);
        match.enroll("Red", red);
        match.enroll("Blue", blue);
        match.enroll("Red", red2);
        match.enroll("Red", red3);
        match.enroll("Blue", blue2);
        match.enroll("Blue", blue3);
        move(red, redSpawn);
        move(blue, blueSpawn);
        match.spawn("Red", red);
        match.spawn("Blue", blue);
        match.central(red, central);
        match.centralIp("Red", "10.0.0.10", "255.255.255.0", "");
        match.centralIp("Blue", "10.0.0.11", "255.255.255.0", "");
        var savedCentral = centralHost.saveWithFullMetadata(level.registryAccess());
        var reloadedCentral = new DeviceEntity(central, centralHost.getBlockState());
        reloadedCentral.loadWithComponents(savedCentral, level.registryAccess());
        require(reloadedCentral.bayDevice(0).ports.getFirst().ip.equals("10.0.0.10")
                && reloadedCentral.bayDevice(1).ports.getFirst().ip.equals("10.0.0.11")
                && reloadedCentral.links.containsKey(128), "central interfaces and backhaul persist in the block");
        match.station("Red", "access", red, redAccess.getBlockPos());
        match.station("Red", "service", red, redService.getBlockPos());
        match.station("Red", "submit", red, redSubmit);
        match.station("Blue", "access", blue, blueAccess.getBlockPos());
        match.station("Blue", "service", blue, blueService.getBlockPos());
        match.station("Blue", "submit", blue, blueSubmit);
        var externalChest = redSpawn.east().south(2);
        var ae2Chest = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getOptional(
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("ae2", "sky_stone_chest"));
        if (ae2Chest.isPresent()) {
            level.setBlockAndUpdate(externalChest, ae2Chest.get().defaultBlockState());
            red.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            interact(red, externalChest);
            require(red.containerMenu != red.inventoryMenu, "the real AE2 chest opens before CTF");
            red.closeContainer();
        }
        move(red, levelReturn);
        move(blue, levelReturn.south());
        red.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(net.minecraft.world.item.Items.DIAMOND));
        match.start();

        await(h, 300, () -> match.state() == MatchClock.State.PREPARATION, match::status, () -> {
            require(!redAccess.network().ping(redAccess.slotId(0), "10.0.0.3").success(), "wall blocks cross-team traffic");
            require(redAccess.network().ping(redAccess.slotId(0), "10.0.0.10").success()
                    && blueAccess.network().ping(blueAccess.slotId(0), "10.0.0.11").success(), "both teams can reach their own central interface during preparation");
            require(!redAccess.network().ping(redAccess.slotId(0), "10.0.0.11").success()
                    && !centralHost.network().ping(centralHost.slotId(0), "10.0.0.11").success(), "central block does not bridge the team networks");
            verifySixParticipants(match, redSpawn, blueSpawn, red, red2, red3, blue, blue2, blue3);
            ArenaInventory.markMatch(red3, "");
            red3.getInventory().clearContent();
            red3.getInventory().setItem(0, new ItemStack(net.minecraft.world.item.Items.DIAMOND));
            move(red3, levelReturn);
            match.playerTick(red3);
            require(red3.blockPosition().equals(redSpawn) && ArenaInventory.hasMatchKit(red3, match.matchId())
                            && red3.getInventory().contains(new ItemStack(NetLab.CTF_BAG.get()))
                            && !red3.getInventory().contains(new ItemStack(net.minecraft.world.item.Items.DIAMOND)),
                    "rejoin from the pre-kit player save applies the current match kit once");
            // Exercise the same player-tick guard that corrects movement across the preparation wall.
            move(red, redSpawn);
            match.playerTick(red);
            move(red, blueSpawn);
            match.playerTick(red);
            require(red.blockPosition().equals(redSpawn), "preparation player tick corrects a cross-wall move to the legal spawn");
            require(match.fixedStation(level, central), "central block is protected while the match runs");
            verifyTopology(match, redSwitch, blueSwitch, false);
            verifyBag(red);
            verifyMultiCable(red);
            verifyInventoryBoundary(red);
            if (ae2Chest.isPresent()) {
                interact(red, externalChest);
                require(red.containerMenu == red.inventoryMenu, "the real AE2 chest cannot be opened during CTF");
                com.mojang.logging.LogUtils.getLogger().info("NetLab CTF GameTest verified AE2 chest access before and during the match");
            }
            verifyEquipmentStock(h, red, redSpawn.west());
            verifyVideo(h, match, red, blue, () -> verifyWebMatch(h, match, red,
                    () -> verifySlaOutage(h, match, centralHost, () -> {
                match.next();
                move(red, blueSpawn);
                match.playerTick(red);
                require(red.blockPosition().equals(blueSpawn), "attack phase permits entering the opposing half after the wall drops");
                move(red, redSpawn);
                verifyTopology(match, redSwitch, blueSwitch, true);
                require(!redAccess.network().ping(redAccess.slotId(0), "10.0.0.99").success(),
                        "an unrelated physical cable cannot route traffic outside the arena");
                require(match.scores().get("Red") == 120 && match.scores().get("Blue") == 120,
                        "working virtual routes award configurable preparation points");
                require(match.canOpenSubmit(red, redSubmit), "participant can open their own server");
                move(red, blueSpawn);
                require(!match.canOpenSubmit(red, blueSubmit), "opposing team server rejects the participant");
                move(red, redSpawn);

                red.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                interact(red, redSubmit);
                require(red.containerMenu instanceof ArenaServerMenu, "team block opens its submission slot");
                var menu = (ArenaServerMenu) red.containerMenu;
                var drive = new ItemStack(NetLab.CTF_FLASH.get());
                require(!menu.getSlot(0).mayPlace(new ItemStack(NetLab.MEMORY_CARD.get())), "ordinary memory card rejected by slot");
                menu.getSlot(0).set(drive);
                require(!menu.clickMenuButton(red, 0) && !drive.isEmpty(), "blank drive denied and preserved");
                expectReject(match, red, redSubmit, "forged");
                match.issue("old-test-grant", new ArenaMatchStore.FlagGrant("previous-match", "Blue", "Red", 0, 0,
                        false, match.centralFlagKey("Blue")));
                expectReject(match, red, redSubmit, "old-test-grant");
                match.issue("own-test-grant", new ArenaMatchStore.FlagGrant(match.matchId(), "Red", "Red", 0, 0,
                        false, match.centralFlagKey("Red")));
                expectReject(match, red, redSubmit, "own-test-grant");
                menu.getSlot(0).set(ItemStack.EMPTY);
                red.closeContainer();
                red.setItemInHand(InteractionHand.MAIN_HAND, drive);
                var blueBackhaul = centralHost.links.remove(128);
                expectUnavailable(h, red, redAccess, drive, () -> {
                    centralHost.links.put(128, blueBackhaul);
                    var acl = new dev.netlab.core.RouterState.Acl("extended");
                    acl.rules.add(dev.netlab.core.AccessLists.parse("extended", "deny tcp any host 10.0.0.11 eq 5420"));
                    acl.rules.add(dev.netlab.core.AccessLists.parse("extended", "permit ip any any"));
                    blueService.device.os().acls.put("CTF_TEST", acl);
                    var port = blueService.device.ports.getFirst();
                    port.aclOut = "CTF_TEST";
                    expectUnavailable(h, red, redAccess, drive, () -> {
                        port.aclOut = "";
                        recordAndSubmit(h, match, red, redAccess, redSubmit, drive);
                    });
                });
            })));
        });
    }

    private static void verifySlaOutage(GameTestHelper h, ArenaMatchStore match, DeviceEntity central, Runnable next) {
        await(h, 160, () -> slaAvailable(match, "Red") && slaAvailable(match, "Blue"),
                () -> "both teams should pass a real SLA check: " + match.webSnapshot(), () -> {
                    var backhaul = central.links.remove(128);
                    require(backhaul != null, "fixture should have a working blue central link");
                    await(h, 150, () -> !slaAvailable(match, "Blue"),
                            () -> "SLA must detect loss of the central cable: " + match.webSnapshot(), () -> {
                                require(slaAvailable(match, "Red"), "the independent red SLA service stays available");
                                central.links.put(128, backhaul);
                                await(h, 150, () -> slaAvailable(match, "Blue"),
                                        () -> "SLA must recover after reconnect: " + match.webSnapshot(), next);
                            });
                });
    }

    private static boolean slaAvailable(ArenaMatchStore match, String team) {
        var availability = (java.util.Map<?, ?>) match.webSnapshot().get("availability");
        return availability.get(team) instanceof java.util.Map<?, ?> status
                && Boolean.TRUE.equals(status.get("available"));
    }

    private static void verifyVideo(GameTestHelper h, ArenaMatchStore match, ServerPlayer player, ServerPlayer other, Runnable next) {
        ArenaWeb.refreshAccess(match.server());
        String base = "http://127.0.0.1:" + Integer.getInteger("netlab.ctf.webPort", 8765);
        var client = java.net.http.HttpClient.newHttpClient();
        String judge = ArenaWebAccess.issue(match, ArenaWebAccess.Role.JUDGE, null);
        String participant = ArenaWebAccess.issue(match, ArenaWebAccess.Role.PARTICIPANT, player.getUUID());
        String playerPath = "/api/video/" + player.getUUID();
        byte[] jpeg = testJpeg();
        require(ArenaVideo.jpegDimensions(jpeg, 854, 480) && !ArenaVideo.jpegDimensions(jpeg, 8, 8),
                "video validation rejects oversized dimensions");
        ArenaVideo.game(player, new ArenaVideoPayload(1, 0, jpeg.length, jpeg));
        require(ArenaVideo.frame(match.webToken(), player.getUUID(), false) == null, "game frame requires prior consent");
        ArenaVideo.game(player, new ArenaVideoPayload(0, 0, -1, new byte[0]));
        ArenaVideo.game(player, new ArenaVideoPayload(2, 0, jpeg.length, java.util.Arrays.copyOfRange(jpeg, 0, 32)));
        require(ArenaVideo.frame(match.webToken(), player.getUUID(), false) == null, "partial game frame stays private");
        ArenaVideo.game(player, new ArenaVideoPayload(2, 32, jpeg.length, java.util.Arrays.copyOfRange(jpeg, 32, jpeg.length)));

        ArenaVideo.game(other, new ArenaVideoPayload(0, 0, -1, new byte[0]));
        ArenaVideo.game(other, new ArenaVideoPayload(1, 0, jpeg.length, jpeg));
        require(ArenaVideo.frame(match.webToken(), other.getUUID(), false) != null,
                "another player's simultaneous screen is stored independently");

        var chain = videoRequest(client, base, "/api/video", participant, null, null, null).thenCompose(response -> {
            String body = new String(response.body(), java.nio.charset.StandardCharsets.UTF_8);
            require(response.statusCode() == 200 && body.contains("\"canCamera\":true") && !body.contains(player.getUUID().toString()),
                    "participant gets permission for their camera without video roster");
            return videoRequest(client, base, playerPath + "/game", participant, null, null, null);
        }).thenCompose(response -> {
            require(response.statusCode() == 403, "participant cannot read the game screen");
            return videoRequest(client, base, playerPath + "/game", judge, null, null, null);
        }).thenCompose(response -> {
            require(response.statusCode() == 200 && java.util.Arrays.equals(jpeg, response.body()),
                    "judge receives assembled game frame exactly");
            var check = java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + playerPath + "/game"))
                    .header("Authorization", "Bearer " + judge)
                    .header("If-None-Match", response.headers().firstValue("ETag").orElseThrow()).build();
            return client.sendAsync(check, java.net.http.HttpResponse.BodyHandlers.ofByteArray());
        }).thenCompose(response -> {
            require(response.statusCode() == 304, "unchanged screen frame uses its ETag");
            return videoRequest(client, base, "/api/video/camera/start", judge, new byte[0], null, base);
        }).thenCompose(response -> {
            require(response.statusCode() == 403, "judge cannot impersonate the participant's camera");
            return videoRequest(client, base, "/api/video/camera/start", participant, new byte[0], null, "https://other.invalid");
        }).thenCompose(response -> {
            require(response.statusCode() == 403, "camera start rejects a cross-origin request");
            return videoRequest(client, base, "/api/video/camera/start", participant, new byte[0], null, base);
        }).thenCompose(response -> {
            require(response.statusCode() == 200, "participant can explicitly start their camera");
            String key = com.google.gson.JsonParser.parseString(new String(response.body(), java.nio.charset.StandardCharsets.UTF_8))
                    .getAsJsonObject().get("session").getAsString();
            return videoRequest(client, base, "/api/video/camera", participant, jpeg, null, base).thenCompose(missing -> {
                require(missing.statusCode() == 409, "upload without the active camera grant is refused");
                return videoRequest(client, base, "/api/video/camera", participant, jpeg, key, base);
            }).thenCompose(upload -> {
                require(upload.statusCode() == 204, "camera frame published");
                return videoRequest(client, base, playerPath + "/camera", judge, null, null, null);
            }).thenCompose(download -> {
                require(download.statusCode() == 200 && java.util.Arrays.equals(jpeg, download.body()),
                        "judge receives the selected camera");
                return videoRequest(client, base, "/api/video/camera/stop", participant, new byte[0], key, base);
            }).thenCompose(stopped -> {
                require(stopped.statusCode() == 204, "camera stop accepted");
                return videoRequest(client, base, playerPath + "/camera", judge, null, null, null);
            });
        });
        await(h, 160, chain::isDone, () -> "video HTTP checks timed out", () -> {
            require(chain.join().statusCode() == 204, "camera stop removes the last JPEG immediately");
            ArenaVideo.game(player, new ArenaVideoPayload(0, 0, 0, new byte[0]));
            require(ArenaVideo.frame(match.webToken(), player.getUUID(), false) == null, "stop purges the Minecraft frame");
            String oldScope = match.webToken();
            match.revokeWebAccess();
            require(ArenaVideo.frame(oldScope, other.getUUID(), false) == null, "revocation removes existing game streams");
            next.run();
        });
    }

    private static byte[] testJpeg() {
        var bytes = new java.io.ByteArrayOutputStream();
        var image = new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_RGB);
        try (var stream = new javax.imageio.stream.MemoryCacheImageOutputStream(bytes)) {
            require(javax.imageio.ImageIO.write(image, "jpeg", stream), "test JPEG encoder is available");
            stream.flush();
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
        return bytes.toByteArray();
    }

    private static java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<byte[]>> videoRequest(
            java.net.http.HttpClient client, String base, String path, String token, byte[] body, String key, String origin) {
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + path))
                .header("Authorization", "Bearer " + token);
        if (key != null) request.header("X-NetLab-Video-Session", key);
        if (origin != null) request.header("Origin", origin);
        if (body != null) request.header("Content-Type", "image/jpeg")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(body));
        return client.sendAsync(request.build(), java.net.http.HttpResponse.BodyHandlers.ofByteArray());
    }

    private static void verifyWebMatch(GameTestHelper h, ArenaMatchStore match, ServerPlayer player, Runnable next) {
        int port = Integer.getInteger("netlab.ctf.webPort", 8765);
        String base = "http://127.0.0.1:" + port;
        var client = java.net.http.HttpClient.newHttpClient();
        ArenaWeb.refreshAccess(match.server());
        String admin = ArenaWebAccess.issue(match, ArenaWebAccess.Role.ADMINISTRATOR, null);
        String participant = ArenaWebAccess.issue(match, ArenaWebAccess.Role.PARTICIPANT, player.getUUID());
        var session = browserRequest(client, base, "/api/session", participant, false);
        var privateTopology = browserRequest(client, base, "/api/topology", participant, false);
        var forbiddenPause = browserRequest(client, base, "/api/admin/pause", participant, true);
        var forbiddenConfig = browserRequest(client, base, "/api/admin/config", participant, false);
        var activeConfig = configPost(client, base, admin, "{\"action\":\"team-create\",\"name\":\"Denied\"}");
        await(h, 100, () -> session.isDone() && privateTopology.isDone() && forbiddenPause.isDone()
                        && forbiddenConfig.isDone() && activeConfig.isDone(),
                () -> "participant web responses timed out", () -> {
                    var response = session.join();
                    require(response.statusCode() == 200 && response.body().contains("\"role\":\"participant\"")
                            && response.body().contains("\"team\":\"Red\""), "participant receives only their team identity");
                    require(privateTopology.join().statusCode() == 401 && forbiddenPause.join().statusCode() == 403,
                            "participant cannot read the judge topology or control the match");
                    require(forbiddenConfig.join().statusCode() == 403 && activeConfig.join().statusCode() == 409
                                    && !match.teams().contains("Denied"),
                            "participant cannot read config, and match settings are locked in preparation");
                    var pause = browserRequest(client, base, "/api/admin/pause", admin, true);
                    await(h, 100, pause::isDone, () -> "web pause timed out", () -> {
                        require(pause.join().statusCode() == 200 && match.state() == MatchClock.State.PAUSED,
                                "same-origin administrator can pause the actual match");
                        var resume = browserRequest(client, base, "/api/admin/resume", admin, true);
                        await(h, 100, resume::isDone, () -> "web resume timed out", () -> {
                            require(resume.join().statusCode() == 200 && match.state() == MatchClock.State.PREPARATION,
                                    "administrator can resume the paused match");
                            match.revokeWebAccess();
                            var revoked = browserRequest(client, base, "/api/admin/pause", admin, true);
                            await(h, 100, revoked::isDone, () -> "revoked access response timed out", () -> {
                                require(revoked.join().statusCode() == 401, "revoked administrator credentials cannot mutate the match");
                                next.run();
                            });
                        });
                    });
                });
    }

    private static java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>> browserRequest(
            java.net.http.HttpClient client, String base, String path, String token, boolean post) {
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + path))
                .header("Authorization", "Bearer " + token);
        if (post) request.header("Origin", base).POST(java.net.http.HttpRequest.BodyPublishers.noBody());
        return client.sendAsync(request.build(), java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    private static java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>> configPost(
            java.net.http.HttpClient client, String base, String token, String payload) {
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/api/admin/config"))
                .header("Authorization", "Bearer " + token).header("Origin", base)
                .header("Content-Type", "application/json")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(payload));
        return client.sendAsync(request.build(), java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    private static void verifyWebSetup(GameTestHelper h, ArenaMatchStore match, ServerPlayer player) {
        String base = "http://127.0.0.1:" + Integer.getInteger("netlab.ctf.webPort", 8765);
        var client = java.net.http.HttpClient.newHttpClient();
        String admin = ArenaWebAccess.issue(match, ArenaWebAccess.Role.ADMINISTRATOR, null);
        String oldJudge = ArenaWebAccess.issue(match, ArenaWebAccess.Role.JUDGE, null);
        var scenarios = java.util.List.of(
                new WebEdit("{", 400),
                new WebEdit("""
                        {"action":"create","name":"WebTest"}
                        """, 200),
                new WebEdit("""
                        {"action":"team-create","name":"Red"}
                        """, 200),
                new WebEdit("""
                        {"action":"team-add","team":"Red","player":"%s"}
                        """.formatted(player.getUUID()), 200),
                new WebEdit("""
                        {"action":"rules","teamSize":5,"preparation":22,"attack":42,"slaThreshold":60,
                         "slaInterval":10,"networkPoints":100,"servicePoints":150,"flagPoints":300,
                         "outagePoints":10,"timeout":"draw"}
                        """, 200),
                new WebEdit("""
                        {"action":"rules","teamSize":0}
                        """, 400),
                new WebEdit("""
                        {"action":"equipment","item":"netlab:laptop","allowed":false}
                        """, 200));
        java.util.concurrent.CompletableFuture<Void> edits = java.util.concurrent.CompletableFuture.completedFuture(null);
        for (var edit : scenarios) {
            edits = edits.thenCompose(ignored -> configPost(client, base, admin, edit.body())
                    .thenAccept(reply -> require(reply.statusCode() == edit.expected(),
                            "web configuration returned HTTP " + reply.statusCode() + ": " + reply.body())));
        }
        var config = edits.thenCompose(ignored -> browserRequest(client, base, "/api/admin/config", admin, false));
        var rotated = edits.thenCompose(ignored -> browserRequest(client, base, "/api/topology", oldJudge, false));
        await(h, 160, () -> config.isDone() && rotated.isDone(), () -> "web configuration timed out", () -> {
            require(config.join().statusCode() == 200 && rotated.join().statusCode() == 401,
                    "creating a match carries the active administrator grant and revokes older observers");
            var snapshot = com.google.gson.JsonParser.parseString(config.join().body()).getAsJsonObject();
            var rules = snapshot.getAsJsonObject("rules");
            require(match.state() == MatchClock.State.LOBBY && "Red".equals(match.teamName(player.getUUID()))
                            && rules.get("preparation").getAsInt() == 22 && rules.get("timeout").getAsString().equals("draw")
                            && snapshot.getAsJsonArray("denied").contains(new com.google.gson.JsonPrimitive("netlab:laptop")),
                    "web edits change the saved match configuration");
            match.reset();
            h.succeed();
        });
    }

    private record WebEdit(String body, int expected) {}

    private static void expectUnavailable(GameTestHelper h, TestPlayer player, DeviceEntity access, ItemStack drive, Runnable next) {
        int previous = player.messages.size();
        interact(player, access.getBlockPos());
        await(h, 100, () -> player.messages.stream().skip(previous).anyMatch(message -> message.contains("служба соперника недоступна")),
                () -> "central service failure: " + player.messages, () -> {
                    require(!drive.has(NetLab.CONFIGURATION.get()), "denied central request leaves a blank flash drive");
                    next.run();
                });
    }

    private static void recordAndSubmit(GameTestHelper h, ArenaMatchStore match, TestPlayer red, DeviceEntity access,
                                        BlockPos redSubmit, ItemStack drive) {
        interact(red, access.getBlockPos());
        await(h, 100, () -> drive.has(NetLab.CONFIGURATION.get()), () -> "flag recording: " + red.messages
                        + " · " + match.status(), () -> {
                    red.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                    interact(red, redSubmit);
                    require(red.containerMenu instanceof ArenaServerMenu, "submission slot reopens after recording");
                    var submit = (ArenaServerMenu) red.containerMenu;
                    submit.getSlot(0).set(drive);
                    require(submit.clickMenuButton(red, 0), "real delivered flag is accepted");
                    require(drive.isEmpty() && match.state() == MatchClock.State.FINISHED, "surrender consumes physical flash and finishes match");
                    require(match.report().get("winner").equals("Red"), "correct winning team");
                    var events = new com.google.gson.Gson().toJsonTree(match.report().get("events")).getAsJsonArray();
                    require(events.asList().stream().map(com.google.gson.JsonElement::getAsJsonObject)
                            .anyMatch(event -> event.get("type").getAsString().equals("finish")
                                    && event.get("value").getAsString().equals("flag")
                                    && event.get("team").getAsString().equals("Red")), "capture victory appears in the match journal");
                    require(!submit.clickMenuButton(red, 0), "submission cannot be repeated after finish");
                    var telemetry = new com.google.gson.Gson().toJsonTree(ArenaTelemetry.snapshot()).getAsJsonObject();
                    require(telemetry.get("delivered").getAsLong() > 0 && telemetry.get("failed").getAsLong() >= 2
                                    && telemetry.getAsJsonArray("recentFailures").asList().stream()
                                    .map(com.google.gson.JsonElement::getAsJsonObject)
                                    .anyMatch(failure -> failure.get("reason").getAsString().contains("ACL")),
                            "telemetry includes both deliveries and the observed ACL denial");
                    match.reset();
                    await(h, 200, () -> match.state() == MatchClock.State.IDLE, match::status, () -> {
                        require(red.getMainHandItem().is(net.minecraft.world.item.Items.DIAMOND), "reset restores original inventory");
                        verifyWebSetup(h, match, red);
                    });
                });
    }

    private static void interact(ServerPlayer player, BlockPos position) {
        var hand = InteractionHand.MAIN_HAND;
        var hit = new BlockHitResult(Vec3.atCenterOf(position), Direction.UP, position, false);
        player.gameMode.useItemOn(player, player.serverLevel(), player.getItemInHand(hand), hand, hit);
    }

    private static void verifyTopology(ArenaMatchStore match, DeviceEntity red, DeviceEntity blue, boolean crossTeam) {
        var view = new com.google.gson.Gson().toJsonTree(ArenaWebTopology.snapshot(match)).getAsJsonObject();
        require(view.getAsJsonArray("players").size() == 6, "judge snapshot includes all six participants");
        require(view.getAsJsonArray("devices").size() >= 6, "judge snapshot includes arena topology");
        var expected = java.util.Set.of(Long.toString(red.slotId(0)), Long.toString(blue.slotId(0)));
        boolean found = false;
        for (var item : view.getAsJsonArray("links")) {
            var link = item.getAsJsonObject();
            String a = link.getAsJsonObject("a").get("device").getAsString();
            String b = link.getAsJsonObject("b").get("device").getAsString();
            if (expected.contains(a) && expected.contains(b) && !a.equals(b)) {
                found = true;
                require(link.get("up").getAsBoolean(), "cross-team link has verified port state");
            }
        }
        require(found == crossTeam, "judge topology honors phase isolation");
    }

    private static void verifySixParticipants(ArenaMatchStore match, BlockPos redSpawn, BlockPos blueSpawn,
                                              TestPlayer... players) {
        require(players.length == 6 && match.webRoster().size() == 6,
                "full fixture starts with six enrolled mock player sessions");
        for (int i = 0; i < players.length; i++) {
            var player = players[i];
            BlockPos expected = i < 3 ? redSpawn : blueSpawn;
            require(match.participant(player), "each enrolled session is an active participant: " + player.getGameProfile().getName());
            require(player.blockPosition().equals(expected), "each participant is moved to the configured legal team spawn");
            require(player.getInventory().contains(new ItemStack(NetLab.CTF_BAG.get()))
                            && player.getInventory().contains(new ItemStack(NetLab.CTF_MULTICABLE.get())),
                    "each participant receives the competitive kit");
        }
    }

    private static void verifyBag(ServerPlayer player) {
        var catalog = ArenaBagItem.catalog();
        require(!catalog.contains(net.minecraft.world.item.Items.STONE)
                && !catalog.contains(NetLab.CTF_FLASH.get()), "bag cannot issue vanilla blocks or flag drives");
        var inventory = player.getInventory();
        NetLab.CTF_BAG.get().use(player.serverLevel(), player, InteractionHand.MAIN_HAND);
        require(player.containerMenu instanceof ArenaBagMenu, "engineer bag opens the catalog");
        var menu = (ArenaBagMenu) player.containerMenu;
        require(!inventory.contains(new ItemStack(NetLab.LAPTOP.get())), "banned equipment omitted from the starter kit");
        var indexList = java.util.stream.IntStream.range(0, menu.catalogSize()).boxed().toList();
        require(indexList.stream().noneMatch(i -> menu.displayStack(i).is(NetLab.LAPTOP.get().asItem())),
                "banned equipment omitted from the bag snapshot");
        catalog = indexList.stream().map(i -> menu.displayStack(i).getItem()).toList();
        int index = catalog.indexOf(NetLab.ACCESS_POINT.get().asItem());
        require(index >= 0 && menu.clickMenuButton(player, index), "bag grants a catalog item to a participant");
        String id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(catalog.get(index)).toString();
        require(menu.preferences().recent().getFirst().equals(id), "granted item is shown in recents");
        require(menu.clickMenuButton(player, ArenaBagMenu.FAVORITE_BUTTON_BASE + index)
                && menu.preferences().favorites().contains(id), "favorites are recorded on the server");
        menu.clickMenuButton(player, index);
        require(inventory.items.stream().filter(stack -> stack.is(NetLab.ACCESS_POINT.get().asItem())).count() == 1,
                "repeated bag buttons do not multiply equipment in the inventory");
        player.closeContainer();
    }

    private static void verifyMultiCable(ServerPlayer player) {
        var inventory = player.getInventory();
        int previous = inventory.selected;
        inventory.selected = 1;
        ItemStack cable = player.getMainHandItem();
        NetLab.CTF_MULTICABLE.get().use(player.serverLevel(), player, InteractionHand.MAIN_HAND);
        require(ArenaMultiCableItem.type(cable).equals("console"), "quick cycling skips denied modes");
        player.setShiftKeyDown(true);
        NetLab.CTF_MULTICABLE.get().use(player.serverLevel(), player, InteractionHand.MAIN_HAND);
        player.setShiftKeyDown(false);
        require(player.containerMenu instanceof ArenaMultiCableMenu, "shift use opens multicable selector");
        var menu = (ArenaMultiCableMenu) player.containerMenu;
        var indexes = java.util.stream.IntStream.range(0, menu.typeCount());
        require(indexes.noneMatch(i -> menu.type(i).equals("crossover")), "blocked mode is absent from the selector");
        int power = java.util.stream.IntStream.range(0, menu.typeCount()).filter(i -> menu.type(i).equals("power")).findFirst().orElseThrow();
        require(menu.clickMenuButton(player, power) && ArenaMultiCableItem.type(cable).equals("power"),
                "selector applies the requested mode on the server");
        inventory.selected = previous;
        require(!menu.clickMenuButton(player, power), "selector stops accepting clicks after switching items");
        player.closeContainer();
    }

    private static void verifyInventoryBoundary(ServerPlayer player) {
        player.openMenu(new net.minecraft.world.SimpleMenuProvider(
                (id, inventory, ignored) -> net.minecraft.world.inventory.ChestMenu.threeRows(id, inventory),
                net.minecraft.network.chat.Component.literal("Ordinary storage")));
        require(player.containerMenu == player.inventoryMenu, "storage containers close during the match");
        var oldDrop = new net.minecraft.world.entity.item.ItemEntity(player.serverLevel(), player.getX(), player.getY(), player.getZ(),
                new ItemStack(net.minecraft.world.item.Items.DIAMOND));
        var pickup = net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(
                new net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent.Pre(player, oldDrop));
        require(pickup.canPickup() == net.neoforged.neoforge.common.util.TriState.FALSE, "old ground items remain outside the match inventory");
    }

    private static void verifyEquipmentStock(GameTestHelper h, ServerPlayer player, BlockPos place) {
        var inventory = player.getInventory();
        int previous = inventory.selected;
        int source = java.util.stream.IntStream.range(0, inventory.items.size())
                .filter(index -> inventory.getItem(index).is(NetLab.ACCESS_POINT.get().asItem())).findFirst().orElseThrow();
        int slot = source < 9 ? source : previous;
        if (source != slot) {
            var old = inventory.getItem(slot);
            inventory.setItem(slot, inventory.getItem(source));
            inventory.setItem(source, old);
        }
        inventory.selected = slot;
        interact(player, place.below());
        inventory.selected = previous;
        h.runAfterDelay(3, () -> {
            require(h.getLevel().getBlockState(place).is(NetLab.ACCESS_POINT.get()), "participant places stock equipment inside the zone");
            require(inventory.getItem(slot).is(NetLab.ACCESS_POINT.get().asItem()), "fresh equipment is replenished after placement");
        });
    }

    private static void expectReject(ArenaMatchStore match, ServerPlayer player, BlockPos submit, String grant) {
        var stack = new ItemStack(NetLab.CTF_FLASH.get());
        var data = new CompoundTag();
        data.putString("ctfGrant", grant);
        stack.set(NetLab.CONFIGURATION.get(), data);
        try {
            match.submit(player, submit, stack);
            throw new GameTestAssertException("invalid flag accepted");
        } catch (IllegalArgumentException expected) {
            require(!stack.isEmpty(), "invalid drive is preserved");
        }
    }

    private static void await(GameTestHelper h, int ticks, java.util.function.BooleanSupplier ready,
                              java.util.function.Supplier<String> details, Runnable run) {
        if (ready.getAsBoolean()) run.run();
        else if (ticks > 0) h.runAfterDelay(1, () -> await(h, ticks - 1, ready, details, run));
        else throw new GameTestAssertException(details.get());
    }

    private static DeviceEntity place(GameTestHelper h, BlockPos pos, boolean isSwitch, String ip) {
        var level = h.getLevel();
        level.setBlockAndUpdate(pos, (isSwitch ? NetLab.SWITCH.get() : NetLab.PC.get()).defaultBlockState());
        var entity = (DeviceEntity) level.getBlockEntity(pos);
        var hardware = Hardware.ensure(entity.device);
        hardware.powered = true;
        hardware.energyRequired = false;
        hardware.energySupplied = true;
        entity.device.ports.getFirst().ip = ip;
        entity.device.ports.getFirst().up = true;
        return entity;
    }

    private static void link(DeviceEntity a, int from, DeviceEntity b, int to) {
        a.links.put(from, new DeviceEntity.Peer(b.getBlockPos().asLong(), to));
        b.links.put(to, new DeviceEntity.Peer(a.getBlockPos().asLong(), from));
    }

    private static void power(GameTestHelper h, DeviceEntity device, BlockPos rackPos) {
        var level = h.getLevel();
        level.setBlockAndUpdate(rackPos, NetLab.RACK.get().defaultBlockState());
        level.setBlockAndUpdate(rackPos.south(), NetLab.ENERGY_CABINET.get().defaultBlockState());
        var rack = (DeviceEntity) level.getBlockEntity(rackPos);
        var bank = (DeviceEntity) level.getBlockEntity(rackPos.south());
        rack.rackSupply = true;
        rack.rackSupplyId = UUID.randomUUID().toString();
        bank.energy = 250_000;
        PowerSystem.connect(bank, PowerGeometry.ENERGY_OUT, rack, PowerGeometry.PSU_IN);
        PowerSystem.connect(rack, PowerGeometry.PSU_OUT, device, PowerGeometry.BOARD_IN);
        require(device.powerLinks.containsKey(PowerGeometry.BOARD_IN), "fixture supplies the switch through FE");
    }

    private static final class TestPlayer extends ServerPlayer {
        final java.util.List<String> messages = new java.util.ArrayList<>();

        TestPlayer(GameTestHelper h, CommonListenerCookie cookie) {
            super(h.getLevel().getServer(), h.getLevel(), cookie.gameProfile(), cookie.clientInformation());
            setNoGravity(true);
        }

        @Override public void sendSystemMessage(net.minecraft.network.chat.Component message) {
            messages.add(message.getString());
            super.sendSystemMessage(message);
        }
    }

    private static TestPlayer join(GameTestHelper h, String name) {
        var server = h.getLevel().getServer();
        var cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), name), false);
        var player = new TestPlayer(h, cookie);
        var connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        NetworkRegistry.configureMockConnection(connection);
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        return player;
    }

    private static void move(ServerPlayer player, BlockPos position) {
        player.setPos(position.getX() + .5, position.getY(), position.getZ() + .5);
    }

    private static void require(boolean passed, String message) {
        if (!passed) throw new GameTestAssertException(message);
    }
}
