package dev.netlab.cyberarena;

import dev.netlab.DeviceEntity;
import dev.netlab.NetLab;
import dev.netlab.api.ApplicationTransport;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

final class ArenaGameService {
    private ArenaGameService() {}

    static DeviceEntity device(ArenaMatchStore match, ArenaMatchStore.Station station) {
        if (station == null) return null;
        var level = match.server().getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(station.dimension())));
        var pos = BlockPos.of(station.position());
        if (level == null || !level.hasChunkAt(pos)) return null;
        return level.getBlockEntity(pos) instanceof DeviceEntity entity ? entity : null;
    }

    static CompletableFuture<Boolean> probe(ArenaMatchStore match, String team) {
        return probe(match, team, "NetLab CTF SLA".getBytes(StandardCharsets.UTF_8));
    }

    private static CompletableFuture<Boolean> probe(ArenaMatchStore match, String team, byte[] challenge) {
        var access = device(match, match.station(team, "access"));
        var service = device(match, match.station(team, "service"));
        var central = match.centralEndpoint(team);
        if (access == null || service == null || central == null || central.device() == null
                || access.getLevel() != service.getLevel() || central.host().getLevel() != service.getLevel())
            return CompletableFuture.completedFuture(false);
        var level = (ServerLevel) access.getLevel();
        var entry = new ApplicationTransport.Endpoint(access, 0);
        var relay = new ApplicationTransport.Endpoint(service, 0);
        return deliver(level, entry, relay, challenge)
                .thenCompose(ok -> ok ? deliver(level, relay, central, challenge) : CompletableFuture.completedFuture(false))
                .thenCompose(ok -> ok ? deliver(level, central, relay, challenge) : CompletableFuture.completedFuture(false))
                .thenCompose(ok -> ok ? deliver(level, relay, entry, challenge) : CompletableFuture.completedFuture(false));
    }

    private static CompletableFuture<Boolean> deliver(ServerLevel level, ApplicationTransport.Endpoint from,
                                                       ApplicationTransport.Endpoint to, byte[] payload) {
        return ApplicationTransport.sendAsync(level, from, to, payload, false)
                .thenApply(receipt -> receipt.success() && Arrays.equals(receipt.payload(), payload));
    }

    static void request(ServerPlayer player, BlockPos pos, ItemStack drive) {
        var match = ArenaMatchStore.get(player.server);
        if (match.state() != MatchClock.State.ATTACK || !match.participant(player))
            throw new IllegalArgumentException("Для записи флага требуется участие в фазе ATTACK");
        if (!match.accessAt(player, pos) || pos.distToCenterSqr(player.position()) > 36)
            throw new IllegalArgumentException("Подойди к компьютеру access своей команды");
        if (!drive.is(NetLab.CTF_FLASH.get()) || drive.has(NetLab.CONFIGURATION.get()))
            throw new IllegalArgumentException("Возьми пустую CTF-флешку в основную руку");
        if (!match.centralReady()) throw new IllegalArgumentException("Центральный CTF-сервер недоступен");
        String team = match.teamName(player.getUUID());
        var targetTeam = match.teams().stream().filter(name -> !name.equals(team)).findFirst().orElseThrow();
        String flagKey = match.centralFlagKey(targetTeam);
        if (flagKey == null) throw new IllegalArgumentException("Для этого матча нет флагов. Создай новый матч.");
        var source = device(match, match.station(team, "access"));
        var target = device(match, match.station(targetTeam, "access"));
        if (source == null || target == null || source.getLevel() != target.getLevel())
            throw new IllegalArgumentException("Обе станции access должны быть загружены");
        if (!match.beginFlagRequest(team)) throw new IllegalArgumentException("Запрос команды уже доставляется");
        String matchId = match.matchId();
        String challenge = UUID.randomUUID().toString();
        var level = player.serverLevel();
        long started = level.getGameTime();
        byte[] request = ("NetLab CTF request " + challenge).getBytes(StandardCharsets.UTF_8);
        byte[] response = ("NetLab CTF response " + challenge).getBytes(StandardCharsets.UTF_8);
        player.sendSystemMessage(Component.literal("CTF · Запрос отправлен. Держи флешку в основной руке до завершения записи."));
        try {
            ApplicationTransport.sendAsync(level, source, target, request, false).thenCompose(receipt -> {
                if (!valid(match, matchId, player, pos, drive, team)
                        || !receipt.success() || !Arrays.equals(receipt.payload(), request)) {
                    String status = receipt.success() ? "запись прервана" : receipt.status();
                    return java.util.concurrent.CompletableFuture.completedFuture(
                            new ApplicationTransport.Receipt(false, status, false, new byte[0], java.util.List.of()));
                }
                return probe(match, targetTeam, request).thenCompose(reachable -> {
                    if (!reachable || !valid(match, matchId, player, pos, drive, team))
                        return CompletableFuture.completedFuture(new ApplicationTransport.Receipt(
                                false, "служба соперника недоступна", false, new byte[0], java.util.List.of()));
                    match.serviceAccessed(team);
                    return ApplicationTransport.sendAsync(level, target, source, response, false);
                });
            }).whenComplete((receipt, error) -> {
                if (!match.matchId().equals(matchId)) return;
                match.endFlagRequest(team);
                if (!valid(match, matchId, player, pos, drive, team) || error != null
                        || !receipt.success() || !Arrays.equals(receipt.payload(), response)) {
                    if (player.server.getPlayerList().getPlayer(player.getUUID()) == player) {
                        String status = error != null || receipt.success() ? "запись прервана" : receipt.status();
                        player.sendSystemMessage(Component.literal("CTF · Флаг не записан · " + status));
                    }
                    return;
                }
                String grantId = UUID.randomUUID().toString();
                var data = new CompoundTag();
                data.putString("ctfGrant", grantId);
                drive.set(NetLab.CONFIGURATION.get(), data);
                drive.set(DataComponents.CUSTOM_NAME, Component.translatable("netlab.ctf.flash.recorded"));
                match.issue(grantId, new ArenaMatchStore.FlagGrant(matchId, targetTeam, team, started,
                        level.getGameTime(), false, flagKey));
                player.containerMenu.broadcastChanges();
                player.sendSystemMessage(Component.literal("CTF · Флаг записан. Вставь флешку в сервер своей команды."));
            });
        } catch (RuntimeException error) {
            match.endFlagRequest(team);
            throw error;
        }
    }

    private static boolean valid(ArenaMatchStore match, String matchId, ServerPlayer player, BlockPos pos,
                                 ItemStack drive, String team) {
        return match.matchId().equals(matchId) && match.state() == MatchClock.State.ATTACK && match.participant(player)
                && player.server.getPlayerList().getPlayer(player.getUUID()) == player
                && player.getMainHandItem() == drive && !drive.isEmpty() && !drive.has(NetLab.CONFIGURATION.get())
                && match.accessAt(player, pos) && pos.distToCenterSqr(player.position()) <= 36
                && match.centralReady();
    }
}
