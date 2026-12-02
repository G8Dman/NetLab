package dev.netlab.cyberarena;

import dev.netlab.NetLab;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Items;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import com.mojang.authlib.GameProfile;

import java.lang.reflect.Method;
import java.util.UUID;

@GameTestHolder(NetLab.ID)
@PrefixGameTestTemplate(false)
public final class CyberArenaSmokeGameTests {
    private CyberArenaSmokeGameTests() {}

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void registrationCommandsAndSavedMap(GameTestHelper h) {
        var wandId = ResourceLocation.fromNamespaceAndPath(NetLab.ID, "cyber_arena_wand");
        var wand = BuiltInRegistries.ITEM.get(wandId);
        require(wand != Items.AIR, "Cyber Arena wand is registered in the item registry");

        var server = h.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var netlab = dispatcher.getRoot().getChild("netlab");
        require(netlab != null, "/netlab command root is registered");
        var ctf = netlab.getChild("ctf");
        require(ctf != null, "/netlab ctf is registered");
        var map = ctf.getChild("map");
        require(map != null && map.getChild("save") != null && map.getChild("load") != null
                && map.getChild("list") != null, "map save/load/list command nodes are registered");
        require(ctf.getChild("pause") != null && ctf.getChild("resume") != null,
                "match pause/resume command nodes are registered");
        require(ctf.getChild("station") != null && ctf.getChild("sla") != null,
                "station and SLA command nodes are registered");
        require(ctf.getChild("server").getChild("central").getChild("set") != null
                && ctf.getChild("server").getChild("team").getChild("set") != null
                && ctf.getChild("endpoint").getChild("add") != null, "physical server configuration is registered");
        require(NetLab.CTF_TEAM_SERVER_ITEM.get() != NetLab.CTF_CENTRAL_SERVER_ITEM.get(),
                "team server and central server are distinct blocks");

        ServerPlayer admin = new net.neoforged.neoforge.common.util.FakePlayer(
                h.getLevel(), new GameProfile(UUID.randomUUID(), "ArenaAdmin")) {
            @Override protected int getPermissionLevel() { return 4; }
        };
        var adminSource = admin.createCommandSourceStack();
        var region = ArenaMaps.ArenaMap.of("smoke", h.getLevel().dimension().location(),
                new BlockPos(10, 60, 10), new BlockPos(15, 70, 12), ArenaRegion.Axis.AUTO);
        var hand = net.minecraft.world.InteractionHand.MAIN_HAND;
        admin.setItemInHand(hand, new net.minecraft.world.item.ItemStack(wand));
        var left = new net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.LeftClickBlock(
                admin, region.cornerA(), net.minecraft.core.Direction.UP,
                net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.LeftClickBlock.Action.START);
        ArenaRegionWand.leftClick(left);
        require(left.isCanceled() && ArenaRegionWand.selection(admin).a.equals(region.cornerA()),
                "the wand sets corner A and cancels block breaking");
        var hit = new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(region.cornerB()),
                net.minecraft.core.Direction.UP, region.cornerB(), false);
        require(wand.useOn(new net.minecraft.world.item.context.UseOnContext(admin, hand, hit)).consumesAction()
                        && ArenaRegionWand.selection(admin).b.equals(region.cornerB()),
                "the wand sets corner B through its use-on-block entry point");
        execute(dispatcher, "netlab ctf map save smoke", adminSource);
        require(ArenaMaps.get(server).get("smoke").isPresent(), "admin map save stores selected bounds");
        execute(dispatcher, "netlab ctf map load smoke", adminSource);
        require(ArenaMapCommands.selectedMap(admin).equals(region), "admin map load restores selection");

        ServerPlayer ordinaryPlayer = FakePlayerFactory.get(h.getLevel(), new GameProfile(UUID.randomUUID(), "ArenaUser"));
        var ordinary = ordinaryPlayer.createCommandSourceStack().withPermission(0);
        var help = ctf.getChild("help");
        require(help != null && help.canUse(ordinary), "players can open CTF help");
        require(execute(dispatcher, "netlab ctf help", ordinary) == 1
                && execute(dispatcher, "netlab ctf help play", ordinary) == 1, "player instructions execute");
        for (String page : new String[]{"setup", "map", "teams", "network", "match", "rules"}) {
            var topic = help.getChild(page);
            require(topic != null && !topic.canUse(ordinary), "admin topic is restricted: " + page);
            require(execute(dispatcher, "netlab ctf help " + page, adminSource) == 1, "admin topic executes: " + page);
        }
        for (var entry : ctf.getChildren())
            if (entry != help) require(!entry.canUse(ordinary), "CTF admin command is restricted: " + entry.getName());
        boolean denied = false;
        try {
            dispatcher.execute("netlab ctf map list", ordinary);
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException expected) {
            denied = true;
        }
        require(denied, "ordinary player cannot execute admin map command");

        ArenaMaps maps = ArenaMaps.get(server);
        CompoundTag saved = maps.save(new CompoundTag(), h.getLevel().registryAccess());
        try {
            Method load = ArenaMaps.class.getDeclaredMethod("load", CompoundTag.class, HolderLookup.Provider.class);
            load.setAccessible(true);
            ArenaMaps restored = (ArenaMaps) load.invoke(null, saved, h.getLevel().registryAccess());
            require(restored.get("smoke").orElseThrow().equals(region), "SavedData NBT roundtrip restores the arena map");
        } catch (ReflectiveOperationException error) {
            throw new GameTestAssertException("SavedData NBT roundtrip could not be invoked: " + error);
        }

        int pauseResult = execute(dispatcher, "netlab ctf pause", adminSource);
        int resumeResult = execute(dispatcher, "netlab ctf resume", adminSource);
        require(pauseResult == 0 && resumeResult == 0 && ArenaMatchStore.get(server).state() == MatchClock.State.IDLE,
                "pause/resume are rejected outside a match without changing state");
        h.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void webRolesAndReport(GameTestHelper h) throws Exception {
        int port = Integer.getInteger("netlab.ctf.webPort", 8765);
        var client = java.net.http.HttpClient.newHttpClient();
        var publicReport = client.send(java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create("http://127.0.0.1:" + port + "/api/report")).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        require(publicReport.statusCode() == 401, "public report requires judge token");
        String token = ArenaMatchStore.get(h.getLevel().getServer()).webToken();
        var judgeReport = client.send(java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create("http://127.0.0.1:" + port + "/api/report?token=" + token)).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        require(judgeReport.statusCode() == 200 && judgeReport.body().contains("flagsIssued")
                && judgeReport.body().contains("telemetry"), "judge report contains result and telemetry aggregates");
        var snapshot = client.send(java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create("http://127.0.0.1:" + port + "/api/snapshot")).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        require(snapshot.statusCode() == 200, "public snapshot is available");
        requirePublicPayloadHasNoSecrets(snapshot.body(), token, "public snapshot");
        var publicMap = client.send(java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create("http://127.0.0.1:" + port + "/api/map")).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        require(publicMap.statusCode() == 200, "public map is available");
        requirePublicPayloadHasNoSecrets(publicMap.body(), token, "public map");
        var cachedMap = client.send(java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create("http://127.0.0.1:" + port + "/api/map"))
                .header("If-None-Match", publicMap.headers().firstValue("ETag").orElseThrow()).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        require(cachedMap.statusCode() == 304 && cachedMap.body().isEmpty(), "unchanged map is not retransmitted");

        var publicTopology = client.send(java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create("http://127.0.0.1:" + port + "/api/topology")).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        require(publicTopology.statusCode() == 401, "public topology requires judge token");
        var judgeTopology = client.send(java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create("http://127.0.0.1:" + port + "/api/topology?token=" + token)).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        require(judgeTopology.statusCode() == 200, "judge token grants topology access");
        require(judgeTopology.body().contains("\"devices\":[")
                        && judgeTopology.body().contains("\"links\":[")
                        && judgeTopology.body().contains("\"players\":["),
                "judge topology includes devices, links, and players arrays");
        var publicEvents = client.send(java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create("http://127.0.0.1:" + port + "/api/events")).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        require(publicEvents.statusCode() == 401, "public requests do not receive the match journal");
        h.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void webAdminActionsRequireAdministrator(GameTestHelper h) {
        int port = Integer.getInteger("netlab.ctf.webPort", 8765);
        var client = java.net.http.HttpClient.newHttpClient();
        var base = java.net.URI.create("http://127.0.0.1:" + port);
        var match = ArenaMatchStore.get(h.getLevel().getServer());
        String admin = ArenaWebAccess.issue(match, ArenaWebAccess.Role.ADMINISTRATOR, null);
        String judge = ArenaWebAccess.issue(match, ArenaWebAccess.Role.JUDGE, null);
        String spectator = ArenaWebAccess.issue(match, ArenaWebAccess.Role.SPECTATOR, null);
        var requests = new java.util.LinkedHashMap<String, java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>>>();
        try {
            requests.put("administrator session", webRequest(client, base.resolve("/api/session"), "GET", admin, null, null));
            requests.put("judge session", webRequest(client, base.resolve("/api/session"), "GET", judge, null, null));
            requests.put("spectator session", webRequest(client, base.resolve("/api/session"), "GET", spectator, null, null));
            requests.put("anonymous session", webRequest(client, base.resolve("/api/session"), "GET", null, null, null));
            requests.put("legacy judge query session", webRequest(client,
                    base.resolve("/api/session?token=" + match.webToken()), "GET", null, null, null));
            requests.put("anonymous admin action", webRequest(client, base.resolve("/api/admin/pause"), "POST", null, null, null));
            requests.put("judge admin action", webRequest(client, base.resolve("/api/admin/pause"), "POST", judge, null, null));
            requests.put("spectator admin action", webRequest(client, base.resolve("/api/admin/pause"), "POST", spectator, null, null));
            requests.put("legacy judge admin action", webRequest(client,
                    base.resolve("/api/admin/pause?token=" + match.webToken()), "POST", null, null, null));
            requests.put("cross-origin admin action", webRequest(client, base.resolve("/api/admin/pause"), "POST", admin,
                    "http://attacker.example", null));
            requests.put("unknown admin action", webRequest(client, base.resolve("/api/admin/not-an-action"), "POST", admin, null, null));
            // This reaches the game thread, so keep it asynchronous and let GameTest ticks advance it.
            requests.put("idle pause", webRequest(client, base.resolve("/api/admin/pause"), "POST", admin, null, null));
        } catch (RuntimeException error) {
            throw new GameTestAssertException("Could not submit Arena Web role requests: " + error);
        }
        awaitWebRequests(h, 80, requests, () -> {
            requireWebRole(requests, "administrator session", 200, "administrator");
            requireWebRole(requests, "judge session", 200, "judge");
            requireWebRole(requests, "spectator session", 200, "spectator");
            requireWebRole(requests, "anonymous session", 200, "spectator");
            requireWebRole(requests, "legacy judge query session", 200, "judge");
            requireWebStatus(requests, "anonymous admin action", 401);
            requireWebStatus(requests, "judge admin action", 403);
            requireWebStatus(requests, "spectator admin action", 403);
            requireWebStatus(requests, "legacy judge admin action", 401);
            requireWebStatus(requests, "cross-origin admin action", 403);
            requireWebStatus(requests, "unknown admin action", 404);
            requireWebStatus(requests, "idle pause", 409);
            require(ArenaMatchStore.get(h.getLevel().getServer()).state() == MatchClock.State.IDLE,
                    "rejected idle pause leaves match idle");
            h.succeed();
        });
    }

    private static java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>> webRequest(
            java.net.http.HttpClient client, java.net.URI uri, String method, String token, String origin, String body) {
        var builder = java.net.http.HttpRequest.newBuilder(uri);
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (origin != null) builder.header("Origin", origin);
        builder.method(method, body == null ? java.net.http.HttpRequest.BodyPublishers.noBody()
                : java.net.http.HttpRequest.BodyPublishers.ofString(body));
        return client.sendAsync(builder.build(), java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    private static void awaitWebRequests(GameTestHelper h, int ticks,
            java.util.Map<String, java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>>> requests,
            Runnable verify) {
        if (requests.values().stream().allMatch(java.util.concurrent.CompletableFuture::isDone)) {
            verify.run();
        } else if (ticks > 0) {
            h.runAfterDelay(1, () -> awaitWebRequests(h, ticks - 1, requests, verify));
        } else {
            throw new GameTestAssertException("Arena Web requests timed out: " + requests.entrySet().stream()
                    .filter(entry -> !entry.getValue().isDone()).map(java.util.Map.Entry::getKey).toList());
        }
    }

    private static void requireWebRole(
            java.util.Map<String, java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>>> requests,
            String name, int status, String role) {
        var response = requests.get(name).join();
        require(response.statusCode() == status && response.body().contains("\"role\":\"" + role + "\""),
                name + " returns role " + role + " (HTTP " + status + ")");
    }

    private static void requireWebStatus(
            java.util.Map<String, java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>>> requests,
            String name, int status) {
        require(requests.get(name).join().statusCode() == status, name + " returns HTTP " + status);
    }

    private static void requirePublicPayloadHasNoSecrets(String body, String token, String endpoint) {
        String lower = body.toLowerCase(java.util.Locale.ROOT);
        require(!body.contains(token)
                        && !lower.contains("password")
                        && !lower.contains("secret")
                        && !lower.contains("privatekey")
                        && !lower.contains("configuration")
                        && !lower.contains("webtoken"),
                endpoint + " excludes judge credentials and private configuration fields");
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void competitiveInventoryRoundTrip(GameTestHelper h) {
        var player = FakePlayerFactory.get(h.getLevel(), new GameProfile(UUID.randomUUID(), "ArenaInventory"));
        player.getInventory().setItem(0, new net.minecraft.world.item.ItemStack(Items.DIAMOND, 7));
        player.getInventory().setItem(36, new net.minecraft.world.item.ItemStack(Items.IRON_BOOTS));
        player.getEnderChestInventory().setItem(0, new net.minecraft.world.item.ItemStack(Items.EMERALD, 3));
        player.containerMenu.setCarried(new net.minecraft.world.item.ItemStack(Items.COAL, 2));
        player.experienceLevel = 9;
        player.experienceProgress = .5f;
        player.totalExperience = 123;
        var saved = ArenaInventory.capture(player);

        ArenaInventory.giveKit(player, item -> true);
        require(player.getInventory().contains(new net.minecraft.world.item.ItemStack(NetLab.CTF_BAG.get())),
                "competitive kit contains bag");
        require(player.getInventory().contains(new net.minecraft.world.item.ItemStack(NetLab.CTF_MULTICABLE.get())),
                "competitive kit contains multicables");
        require(player.getInventory().items.stream().filter(stack -> stack.is(NetLab.CTF_FLASH.get())).count() == 3,
                "competitive kit provides three physical blank flash drives");
        require(player.getEnderChestInventory().isEmpty() && player.containerMenu.getCarried().isEmpty(),
                "kit issue clears ender chest and carried item");

        var cable = player.getInventory().items.stream()
                .filter(stack -> stack.getItem() instanceof ArenaMultiCableItem).findFirst().orElseThrow();
        player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, cable);
        cable.getItem().use(h.getLevel(), player, net.minecraft.world.InteractionHand.MAIN_HAND);
        require(ArenaMultiCableItem.type(cable).equals("copper"), "multicable is inactive outside a match");

        player.getInventory().clearContent();
        player.getEnderChestInventory().clearContent();
        ArenaInventory.restore(player, saved);
        require(player.getInventory().getItem(0).is(Items.DIAMOND) && player.getInventory().getItem(0).getCount() == 7,
                "original inventory slot is restored");
        require(player.getInventory().getItem(36).is(Items.IRON_BOOTS), "original armor is restored");
        require(player.getEnderChestInventory().getItem(0).is(Items.EMERALD), "original ender chest is restored");
        require(player.containerMenu.getCarried().is(Items.COAL), "carried item is restored");
        require(player.experienceLevel == 9 && player.experienceProgress == .5f && player.totalExperience == 123,
                "experience is restored");
        h.succeed();
    }

    private static int execute(com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack> dispatcher,
                               String command, net.minecraft.commands.CommandSourceStack source) {
        try {
            return dispatcher.execute(command, source);
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException error) {
            throw new GameTestAssertException("Command failed unexpectedly: " + command + ": " + error.getMessage());
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new GameTestAssertException(message);
    }
}
