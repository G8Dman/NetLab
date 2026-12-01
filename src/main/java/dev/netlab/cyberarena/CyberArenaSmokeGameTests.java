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
        require(ctf.getChild("flag") != null && ctf.getChild("flag").getChild("request") != null
                && ctf.getChild("flag").getChild("submit") != null && ctf.getChild("scores") != null,
                "public flag request/submit and scores commands are registered");

        ServerPlayer admin = FakePlayerFactory.get(h.getLevel(), new GameProfile(UUID.randomUUID(), "ArenaAdmin"));
        var adminSource = admin.createCommandSourceStack().withPermission(4);
        var region = ArenaMaps.ArenaMap.of("smoke", h.getLevel().dimension().location(),
                new BlockPos(10, 60, 10), new BlockPos(15, 70, 12), ArenaRegion.Axis.AUTO);
        ArenaRegionWand.setSelection(admin, region.cornerA(), region.cornerB(), region.dimension(), region.region().axis());
        execute(dispatcher, "netlab ctf map save smoke", adminSource);
        require(ArenaMaps.get(server).get("smoke").isPresent(), "admin map save stores selected bounds");
        execute(dispatcher, "netlab ctf map load smoke", adminSource);
        require(ArenaMapCommands.selectedMap(admin).equals(region), "admin map load restores selection");

        ServerPlayer ordinaryPlayer = FakePlayerFactory.get(h.getLevel(), new GameProfile(UUID.randomUUID(), "ArenaUser"));
        var ordinary = ordinaryPlayer.createCommandSourceStack().withPermission(0);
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
        require(snapshot.statusCode() == 200 && !snapshot.body().contains(token), "public snapshot excludes judge token");
        h.succeed();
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

        ArenaInventory.giveKit(player);
        require(player.getInventory().contains(new net.minecraft.world.item.ItemStack(NetLab.CTF_BAG.get())),
                "competitive kit contains bag");
        require(player.getInventory().contains(new net.minecraft.world.item.ItemStack(NetLab.CTF_MULTICABLE.get())),
                "competitive kit contains multicables");
        require(player.getEnderChestInventory().isEmpty() && player.containerMenu.getCarried().isEmpty(),
                "kit issue clears ender chest and carried item");

        var cable = player.getInventory().items.stream()
                .filter(stack -> stack.getItem() instanceof ArenaMultiCableItem).findFirst().orElseThrow();
        player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, cable);
        cable.getItem().use(h.getLevel(), player, net.minecraft.world.InteractionHand.MAIN_HAND);
        require(ArenaMultiCableItem.type(cable).equals("crossover"), "multicable cycles its cable type");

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
