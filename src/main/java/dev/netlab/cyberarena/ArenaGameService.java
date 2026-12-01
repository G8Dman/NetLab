package dev.netlab.cyberarena;

import dev.netlab.DeviceEntity;
import dev.netlab.NetLab;
import dev.netlab.api.ApplicationTransport;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

final class ArenaGameService {
    private ArenaGameService() {}

    private static DeviceEntity device(ArenaMatchStore match, ArenaMatchStore.Station station) {
        if (station == null) return null;
        var level = match.server().getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(station.dimension())));
        if (level == null || !level.hasChunkAt(BlockPos.of(station.position()))) return null;
        return level.getBlockEntity(BlockPos.of(station.position())) instanceof DeviceEntity entity ? entity : null;
    }

    static void request(ServerPlayer player) {
        var match = ArenaMatchStore.get(player.server);
        if (match.state() != MatchClock.State.ATTACK) throw new IllegalArgumentException("Запрашивать флаг можно только в фазе ATTACK");
        String team = match.teamName(player.getUUID());
        if (team == null) throw new IllegalArgumentException("Ты не участвуешь в матче");
        var targetTeam = match.teams().stream().filter(name -> !name.equals(team)).findFirst().orElseThrow();
        var sourceStation = match.station(team, "access");
        var targetStation = match.station(targetTeam, "access");
        var source = device(match, sourceStation);
        var target = device(match, targetStation);
        if (source == null || target == null) throw new IllegalArgumentException("Игровые станции не загружены или заменены");
        if (source.getLevel() != player.serverLevel() || source.getBlockPos().distToCenterSqr(player.position()) > 36)
            throw new IllegalArgumentException("Подойди к станции access своей команды");
        String matchId = match.matchId();
        String id = UUID.randomUUID().toString();
        long started = player.serverLevel().getGameTime();
        byte[] request = ("CTF1\n" + matchId + "\n" + id + "\n" + team).getBytes(StandardCharsets.UTF_8);
        player.sendSystemMessage(Component.literal("CTF: запрос отправлен через сеть NetLab"));
        ApplicationTransport.sendAsync((ServerLevel) source.getLevel(), source, target, request, false).thenAccept(receipt -> {
            var current = ArenaMatchStore.get(player.server);
            if (!current.matchId().equals(matchId) || current.state() != MatchClock.State.ATTACK) return;
            if (!receipt.success()) {
                player.sendSystemMessage(Component.literal("CTF: доставка не удалась: " + receipt.status()));
                return;
            }
            var delivered = player.serverLevel().getGameTime();
            current.issue(id, new ArenaMatchStore.FlagGrant(matchId, targetTeam, team, started, delivered, false));
            var card = new ItemStack(NetLab.MEMORY_CARD.get());
            var data = new CompoundTag();
            data.putString("ctfGrant", id);
            card.set(NetLab.CONFIGURATION.get(), data);
            card.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, Component.literal("CTF-флешка"));
            if (!player.addItem(card)) player.drop(card, false);
            player.sendSystemMessage(Component.literal("CTF: флаг получен · SLA " + (delivered - started) / 20 + "/" + current.slaSeconds() + " с"));
        });
    }
}
