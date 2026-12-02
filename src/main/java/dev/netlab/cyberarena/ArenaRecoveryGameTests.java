package dev.netlab.cyberarena;

import dev.netlab.NetLab;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.minecraft.server.network.CommonListenerCookie;
import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.UUID;

@GameTestHolder(NetLab.ID)
@PrefixGameTestTemplate(false)
public final class ArenaRecoveryGameTests {
    private ArenaRecoveryGameTests() {}

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void offlineInventoryAndReturnSurviveSavedDataReload(GameTestHelper h) {
        ServerPlayer original = null;
        ServerPlayer rejoined = null;
        try {
            var server = h.getLevel().getServer();
            original = join(h, UUID.randomUUID(), "RecoveryBefore");
            var origin = h.absolutePos(new BlockPos(2, 2, 2));
            original.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            original.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 7));
            original.getEnderChestInventory().setItem(0, new ItemStack(Items.EMERALD, 4));
            original.containerMenu.setCarried(new ItemStack(Items.GOLD_INGOT, 2));
            original.experienceLevel = 13;
            original.experienceProgress = .375f;
            original.totalExperience = 321;

            var savedInventory = ArenaInventory.capture(original);
            var before = newStore(server);
            var data = field(ArenaMatchStore.class, "data").get(before);
            var returns = field(data.getClass(), "returns").get(data);
            Class<?> positionType = Class.forName(ArenaMatchStore.class.getName() + "$Position");
            Constructor<?> positionConstructor = positionType.getDeclaredConstructor(
                    String.class, double.class, double.class, double.class, float.class, float.class);
            positionConstructor.setAccessible(true);
            Object position = positionConstructor.newInstance(
                    h.getLevel().dimension().location().toString(), original.getX(), original.getY(), original.getZ(),
                    original.getYRot(), original.getXRot());
            ((java.util.Map<UUID, Object>) returns).put(original.getUUID(), position);
            ((java.util.Map<UUID, CompoundTag>) field(ArenaMatchStore.class, "inventories").get(before))
                    .put(original.getUUID(), savedInventory);

            CompoundTag tag = before.save(new CompoundTag(), h.getLevel().registryAccess());
            ArenaMatchStore reloaded = ArenaMatchStore.fromSave(server, tag);

            server.getPlayerList().remove(original);
            rejoined = join(h, original.getUUID(), "RecoveryAfter");
            rejoined.setPos(origin.getX() + 8.5, origin.getY(), origin.getZ() + .5);
            rejoined.getInventory().setItem(0, new ItemStack(Items.COOKIE, 3));
            reloaded.playerTick(rejoined);

            require(Math.abs(rejoined.getX() - (origin.getX() + .5)) < .01
                            && Math.abs(rejoined.getZ() - (origin.getZ() + .5)) < .01,
                    "rejoin restores the durable pre-match position");
            require(rejoined.getInventory().getItem(0).is(Items.DIAMOND)
                            && rejoined.getInventory().getItem(0).getCount() == 7,
                    "rejoin restores the original inventory instead of the arena kit");
            require(rejoined.getEnderChestInventory().getItem(0).is(Items.EMERALD)
                            && rejoined.getEnderChestInventory().getItem(0).getCount() == 4,
                    "rejoin restores the ender chest");
            require(rejoined.containerMenu.getCarried().is(Items.GOLD_INGOT)
                            && rejoined.containerMenu.getCarried().getCount() == 2,
                    "rejoin restores the cursor stack");
            require(rejoined.experienceLevel == 13 && rejoined.totalExperience == 321
                            && Math.abs(rejoined.experienceProgress - .375f) < .001f,
                    "rejoin restores experience state");
            require(!reloaded.participant(rejoined), "rejoin after IDLE cleanup is not treated as an active participant");
            h.succeed();
        } catch (ReflectiveOperationException error) {
            throw new GameTestAssertException("saved-data recovery fixture failed: " + error);
        } finally {
            if (original != null) removeIfPresent(h, original);
            if (rejoined != null) removeIfPresent(h, rejoined);
        }
    }

    private static ArenaMatchStore newStore(net.minecraft.server.MinecraftServer server) throws ReflectiveOperationException {
        Constructor<ArenaMatchStore> constructor = ArenaMatchStore.class.getDeclaredConstructor(net.minecraft.server.MinecraftServer.class);
        constructor.setAccessible(true);
        return constructor.newInstance(server);
    }

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static ServerPlayer join(GameTestHelper h, UUID id, String name) {
        var server = h.getLevel().getServer();
        var cookie = CommonListenerCookie.createInitial(new GameProfile(id, name), false);
        var player = new ServerPlayer(server, h.getLevel(), cookie.gameProfile(), cookie.clientInformation());
        player.setNoGravity(true);
        var connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        NetworkRegistry.configureMockConnection(connection);
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        return player;
    }

    private static void removeIfPresent(GameTestHelper h, ServerPlayer player) {
        var list = h.getLevel().getServer().getPlayerList();
        if (list.getPlayer(player.getUUID()) == player) list.remove(player);
    }

    private static void require(boolean passed, String message) {
        if (!passed) throw new GameTestAssertException(message);
    }
}
