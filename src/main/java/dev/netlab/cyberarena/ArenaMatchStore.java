package dev.netlab.cyberarena;

import com.google.gson.Gson;
import dev.netlab.StoredJson;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Server-owned match configuration and durable player return positions. */
final class ArenaMatchStore extends SavedData {
    private static final Gson JSON = new Gson();
    private static final String DATA_ID = "netlab_cyber_arena_match";
    private static final long TICKS_PER_MINUTE = 1200;
    private static final TicketType<ChunkPos> SNAPSHOT_TICKET =
            TicketType.create("netlab_arena_snapshot", java.util.Comparator.comparingLong(ChunkPos::toLong));

    private record Position(String dimension, double x, double y, double z, float yaw, float pitch) {
        static Position of(ServerPlayer player) {
            return new Position(player.serverLevel().dimension().location().toString(),
                    player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
        }
        BlockPos block() { return BlockPos.containing(x, y, z); }
        ServerLevel level(MinecraftServer server) {
            return server.getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(dimension)));
        }
        boolean move(ServerPlayer player) {
            ServerLevel destination = level(player.server);
            if (destination == null) return false;
            player.stopRiding();
            boolean moved = ArenaMatchEvents.movePlayer(player, destination, x, y, z, yaw, pitch);
            if (moved) {
                player.setDeltaMovement(0, 0, 0);
                player.resetFallDistance();
            }
            return moved;
        }
    }

    private record Bounds(String key, String dimension, int minY, int maxY, ArenaRegion horizontal) {
        static Bounds of(ArenaMaps.ArenaMap map) {
            return new Bounds(map.key(), map.dimension().toString(), map.cornerA().getY(), map.cornerB().getY(), map.region());
        }
        boolean contains(ServerLevel level, BlockPos pos) {
            return dimension.equals(level.dimension().location().toString())
                    && pos.getY() >= minY && pos.getY() <= maxY
                    && horizontal.contains(pos.getX(), pos.getZ());
        }
        ServerLevel level(MinecraftServer server) {
            return server.getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(dimension)));
        }
        ArenaMaps.ArenaMap arena() {
            return new ArenaMaps.ArenaMap(key, ResourceLocation.parse(dimension),
                    new BlockPos(horizontal.minX(), minY, horizontal.minZ()),
                    new BlockPos(horizontal.maxX(), maxY, horizontal.maxZ()), horizontal);
        }
    }

    private static final class Team {
        final Set<UUID> members = new java.util.LinkedHashSet<>();
        Position spawn;
    }

    record Station(String dimension, long position, String team, String role) {}
    record FlagGrant(String match, String issuedBy, String issuedTo, long started, long delivered, boolean redeemed) {}
    private static final class Data {
        String name = "";
        String matchId = "";
        String webToken = UUID.randomUUID().toString();
        final Map<String, Station> stations = new LinkedHashMap<>();
        final Map<String, FlagGrant> flags = new LinkedHashMap<>();
        final Map<String, Integer> scores = new LinkedHashMap<>();
        String winner = "";
        int slaSeconds = 120;
        Bounds bounds;
        final Map<String, Team> teams = new LinkedHashMap<>();
        final Map<UUID, Position> returns = new LinkedHashMap<>();
        int teamSize = 3;
        int preparationMinutes = 30;
        int attackMinutes = 45;
        String terrainId;
        MatchClock.Snapshot clock;
    }

    private final MinecraftServer server;
    private Data data = new Data();
    private final Map<UUID, CompoundTag> inventories = new LinkedHashMap<>();
    private MatchClock clock = new MatchClock();
    private final Map<UUID, Position> lastLegal = new LinkedHashMap<>();
    private ArenaTerrain.Capture capture;
    private String pendingTerrainId;
    private ArenaTerrain.Restore restoration;
    private String terrainFailure;
    private ArenaTerrain.Progress terrainProgress;
    private ServerLevel ticketLevel;
    private ChunkPos ticketChunk;

    private ArenaMatchStore(MinecraftServer server) { this.server = server; }

    MinecraftServer server() { return server; }
    String matchId() { return data.matchId; }
    String teamName(UUID player) {
        return data.teams.entrySet().stream().filter(entry -> entry.getValue().members.contains(player))
                .map(Map.Entry::getKey).findFirst().orElse(null);
    }
    Station station(String team, String role) {
        return data.stations.get(team + ":" + role);
    }
    Map<String, Integer> scores() { return java.util.Collections.unmodifiableMap(data.scores); }
    int slaSeconds() { return data.slaSeconds; }
    String webToken() { return data.webToken; }
    ArenaMaps.ArenaMap arena() { return data.bounds == null ? null : data.bounds.arena(); }

    Map<String, Object> webSnapshot() {
        var result = new LinkedHashMap<String, Object>();
        result.put("match", data.name); result.put("phase", state().name());
        result.put("remainingSeconds", Math.max(0, clock.remainingTicks(now()) / 20));
        result.put("teams", data.teams.keySet()); result.put("scores", data.scores);
        result.put("winner", data.winner); result.put("slaSeconds", data.slaSeconds);
        result.put("arena", data.bounds == null ? "" : data.bounds.key);
        return result;
    }

    Map<String, Object> report() {
        var result = new LinkedHashMap<String, Object>(webSnapshot());
        result.put("flagsIssued", data.flags.size());
        result.put("flagsRedeemed", data.flags.values().stream().filter(FlagGrant::redeemed).count());
        result.put("deliveriesWithinSla", data.flags.values().stream().filter(flag -> flag.delivered() - flag.started() <= data.slaSeconds * 20L).count());
        result.put("telemetry", ArenaTelemetry.snapshot());
        return result;
    }

    static ArenaMatchStore get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new Factory<>(() -> new ArenaMatchStore(server), (tag, registries) -> {
                    var store = new ArenaMatchStore(server);
                    store.data = JSON.fromJson(StoredJson.get(tag, "match"), Data.class);
                    var savedInventories = tag.getCompound("inventories");
                    for (String key : savedInventories.getAllKeys())
                        store.inventories.put(UUID.fromString(key), savedInventories.getCompound(key));
                    store.clock = MatchClock.restore(store.data.clock, store.now());
                    return store;
                }, null), DATA_ID);
    }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        data.clock = clock.snapshot(now());
        StoredJson.put(tag, "match", JSON.toJson(data));
        var savedInventories = new CompoundTag();
        inventories.forEach((id, inventory) -> savedInventories.put(id.toString(), inventory));
        tag.put("inventories", savedInventories);
        return tag;
    }

    private long now() { return server.overworld().getGameTime(); }
    MatchClock.State state() { return clock.state(); }
    boolean wallActive() { return clock.activePhase() == MatchClock.State.PREPARATION; }
    Set<String> teams() { return Set.copyOf(data.teams.keySet()); }

    private void require(MatchClock.State expected) {
        if (state() != expected) throw new IllegalArgumentException("Для этой команды требуется фаза " + expected);
        if (capture != null) throw new IllegalArgumentException("Идёт сохранение исходного состояния арены");
    }

    void create(String name, ArenaMaps.ArenaMap map) {
        require(MatchClock.State.IDLE);
        if (!data.returns.isEmpty() || !inventories.isEmpty())
            throw new IllegalArgumentException("Сначала восстанови позиции и вещи участников прошлого матча");
        data = new Data();
        ArenaTelemetry.reset();
        data.name = name;
        if (map != null) data.bounds = Bounds.of(map);
        clock.transition(MatchClock.State.LOBBY, now());
        setDirty();
    }

    void select(ArenaMaps.ArenaMap map) {
        require(MatchClock.State.LOBBY);
        data.bounds = Bounds.of(map);
        for (var team : data.teams.values()) team.spawn = null;
        setDirty();
    }

    void teamCreate(String name) {
        require(MatchClock.State.LOBBY);
        if (data.teams.size() >= 2 || data.teams.containsKey(name))
            throw new IllegalArgumentException("Нужно два уникальных названия команд");
        data.teams.put(name, new Team());
        setDirty();
    }

    private Team team(String name) {
        var team = data.teams.get(name);
        if (team == null) throw new IllegalArgumentException("Неизвестная команда " + name);
        return team;
    }

    private Team teamOf(UUID player) {
        return data.teams.values().stream().filter(team -> team.members.contains(player)).findFirst().orElse(null);
    }

    void enroll(String name, ServerPlayer player) {
        require(MatchClock.State.LOBBY);
        var target = team(name);
        UUID id = player.getUUID();
        if (target.members.contains(id)) return;
        if (target.members.size() >= data.teamSize) throw new IllegalArgumentException("Команда заполнена");
        var previous = teamOf(id);
        if (previous != null) previous.members.remove(id);
        target.members.add(id);
        setDirty();
    }

    void remove(ServerPlayer player) {
        require(MatchClock.State.LOBBY);
        var previous = teamOf(player.getUUID());
        if (previous != null) {
            previous.members.remove(player.getUUID());
            setDirty();
        }
    }

    String roster() {
        var lines = new ArrayList<String>();
        data.teams.forEach((name, team) -> {
            var names = team.members.stream().map(id -> {
                var player = server.getPlayerList().getPlayer(id);
                return player == null ? id.toString() : player.getGameProfile().getName();
            }).toList();
            lines.add(name + " (" + names.size() + "/" + data.teamSize + ") " + String.join(", ", names));
        });
        return lines.isEmpty() ? "Команды ещё не созданы" : String.join("\n", lines);
    }

    void size(int size) {
        require(MatchClock.State.LOBBY);
        if (data.teams.values().stream().anyMatch(team -> team.members.size() > size))
            throw new IllegalArgumentException("Сначала убери лишних участников");
        data.teamSize = size;
        setDirty();
    }

    void duration(boolean preparation, int minutes) {
        require(MatchClock.State.LOBBY);
        if (preparation) data.preparationMinutes = minutes;
        else data.attackMinutes = minutes;
        setDirty();
    }

    void sla(int seconds) {
        require(MatchClock.State.LOBBY);
        data.slaSeconds = seconds;
        setDirty();
    }

    void station(String team, String role, ServerPlayer player, BlockPos pos) {
        require(MatchClock.State.LOBBY);
        team(team);
        if (!Set.of("access", "submit").contains(role)) throw new IllegalArgumentException("Роль: access или submit");
        if (!(player.serverLevel().getBlockEntity(pos) instanceof dev.netlab.DeviceEntity))
            throw new IllegalArgumentException("Смотри на сетевое устройство NetLab");
        data.stations.put(team + ":" + role, new Station(player.serverLevel().dimension().location().toString(), pos.asLong(), team, role));
        setDirty();
    }

    FlagGrant grant(String id) { return data.flags.get(id); }
    void issue(String id, FlagGrant grant) { data.flags.put(id, grant); setDirty(); persist(); }

    private ArenaRegion.Side half(Team team) {
        return data.teams.values().iterator().next() == team ? ArenaRegion.Side.A : ArenaRegion.Side.B;
    }

    private boolean clearSpawn(Team team, Position spawn, ServerLevel level) {
        BlockPos pos = spawn.block();
        return data.bounds != null && data.bounds.contains(level, pos)
                && data.bounds.contains(level, pos.above())
                && data.bounds.horizontal.side(pos.getX(), pos.getZ()) == half(team)
                && level.getWorldBorder().isWithinBounds(pos)
                && level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                && level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty()
                && level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), net.minecraft.core.Direction.UP);
    }

    void spawn(String name, ServerPlayer player) {
        require(MatchClock.State.LOBBY);
        var team = team(name);
        var pos = player.blockPosition();
        var spawn = new Position(player.serverLevel().dimension().location().toString(), pos.getX() + .5,
                pos.getY(), pos.getZ() + .5, player.getYRot(), player.getXRot());
        if (!clearSpawn(team, spawn, player.serverLevel()))
            throw new IllegalArgumentException("Выбери свободное место с опорой на половине команды");
        team.spawn = spawn;
        setDirty();
    }

    void start() {
        require(MatchClock.State.LOBBY);
        startingPlayers();
        for (String name : data.teams.keySet()) if (station(name, "access") == null || station(name, "submit") == null)
            throw new IllegalArgumentException("Назначь станции access и submit каждой команде");
        pendingTerrainId = UUID.randomUUID().toString();
        try {
            capture = ArenaTerrain.beginCapture(data.bounds.level(server), data.bounds.arena(), pendingTerrainId);
            terrainProgress = capture.progress();
            terrainFailure = null;
        } catch (IOException error) {
            throw new IllegalArgumentException("Не удалось начать снимок арены: " + error.getMessage(), error);
        }
    }

    private Map<ServerPlayer, Position> startingPlayers() {
        if (data.bounds == null || data.teams.size() != 2)
            throw new IllegalArgumentException("Выбери арену и создай две команды");
        var entrants = new LinkedHashMap<ServerPlayer, Position>();
        for (var team : data.teams.values()) {
            var spawn = team.spawn;
            if (spawn == null || spawn.level(server) == null || !clearSpawn(team, spawn, spawn.level(server)))
                throw new IllegalArgumentException("Назначь безопасную точку спавна каждой команде");
            if (team.members.size() != data.teamSize) throw new IllegalArgumentException("Заполни обе команды");
            for (var id : team.members) {
                var player = server.getPlayerList().getPlayer(id);
                if (player == null || !player.isAlive() || player.isSpectator())
                    throw new IllegalArgumentException("Все участники должны быть в игре и живы");
                entrants.put(player, spawn);
            }
        }
        return entrants;
    }

    private void startAfterCapture() {
        var entrants = startingPlayers();
        data.terrainId = pendingTerrainId;
        data.matchId = UUID.randomUUID().toString();
        for (String name : data.teams.keySet()) {
            if (station(name, "access") == null || station(name, "submit") == null)
                throw new IllegalArgumentException("Назначь станции access и submit каждой команде");
            data.scores.put(name, 0);
        }
        for (var player : entrants.keySet()) {
            data.returns.put(player.getUUID(), Position.of(player));
            inventories.put(player.getUUID(), ArenaInventory.capture(player));
        }
        clock.transition(MatchClock.State.PREPARATION, now(), data.preparationMinutes * TICKS_PER_MINUTE);
        persist();
        entrants.keySet().forEach(ArenaInventory::giveKit);
        for (var entry : entrants.entrySet()) {
            if (!entry.getValue().move(entry.getKey())) {
                reset();
                throw new IllegalArgumentException("Телепортация на арену отменена");
            }
        }
        announce();
    }

    void pause() { clock.pause(now()); persist(); announce(); }
    void resume() { clock.resume(now()); persist(); announce(); }
    void next() {
        if (state() == MatchClock.State.PREPARATION)
            clock.transition(MatchClock.State.ATTACK, now(), data.attackMinutes * TICKS_PER_MINUTE);
        else if (state() == MatchClock.State.ATTACK) clock.transition(MatchClock.State.FINISHED, now());
        else throw new IllegalArgumentException("Переключать фазу можно в PREPARATION и ATTACK");
        persist();
        announce();
    }

    void reset() {
        if (state() == MatchClock.State.IDLE) throw new IllegalArgumentException("Нет матча для сброса");
        capture = null;
        releaseChunk();
        pendingTerrainId = null;
        terrainFailure = null;
        terrainProgress = null;
        if (state() == MatchClock.State.PAUSED) clock.resume(now());
        if (state() != MatchClock.State.RESETTING) clock.transition(MatchClock.State.RESETTING, now());
        persist();
        if (data.terrainId == null) finishReset();
    }

    private void finishReset() {
        releaseChunk();
        if (data.terrainId != null) {
            // Keep the durable RESETTING record until restored chunks have reached disk.
            data.bounds.level(server).getChunkSource().save(true);
        }
        for (var id : new ArrayList<>(data.returns.keySet())) {
            var player = server.getPlayerList().getPlayer(id);
            if (player != null) restore(player, false);
        }
        server.getPlayerList().saveAll();
        lastLegal.clear();
        data.terrainId = null;
        restoration = null;
        terrainProgress = null;
        clock.transition(MatchClock.State.IDLE, now());
        persist();
    }

    String submit(ServerPlayer player) {
        if (state() != MatchClock.State.ATTACK) throw new IllegalArgumentException("Сдавать флаг можно только в фазе ATTACK");
        String team = teamName(player.getUUID());
        if (team == null) throw new IllegalArgumentException("Ты не участвуешь в матче");
        var submit = station(team, "submit");
        if (submit == null || !submit.dimension().equals(player.serverLevel().dimension().location().toString())
                || BlockPos.of(submit.position()).distToCenterSqr(player.position()) > 36)
            throw new IllegalArgumentException("Подойди к станции submit своей команды");
        var stack = player.getMainHandItem();
        if (!stack.is(dev.netlab.NetLab.MEMORY_CARD.get())) throw new IllegalArgumentException("Возьми флешку с флагом в основную руку");
        String id = stack.getOrDefault(dev.netlab.NetLab.CONFIGURATION.get(), new CompoundTag()).getString("ctfGrant");
        var grant = data.flags.get(id);
        if (id.isBlank() || grant == null || grant.redeemed() || !grant.match().equals(data.matchId)
                || !grant.issuedTo().equals(team) || grant.issuedBy().equals(team))
            throw new IllegalArgumentException("Флешка не содержит действительный флаг для этой команды");
        data.flags.put(id, new FlagGrant(grant.match(), grant.issuedBy(), grant.issuedTo(), grant.started(), grant.delivered(), true));
        int points = grant.delivered() - grant.started() <= data.slaSeconds * 20L ? 1000 : 250;
        data.scores.merge(team, points, Integer::sum);
        data.winner = team;
        stack.shrink(1);
        clock.transition(MatchClock.State.FINISHED, now());
        persist();
        announce();
        return "Флаг принят. SLA " + ((grant.delivered() - grant.started()) / 20) + "/" + data.slaSeconds
                + " с · +" + points + " очков · победила " + team;
    }

    void stop() {
        if (state() == MatchClock.State.PAUSED) clock.resume(now());
        if (state() != MatchClock.State.PREPARATION && state() != MatchClock.State.ATTACK)
            throw new IllegalArgumentException("Для завершения нужен запущенный матч");
        clock.transition(MatchClock.State.FINISHED, now());
        persist();
        announce();
    }

    private void restore(ServerPlayer player, boolean flush) {
        var position = data.returns.get(player.getUUID());
        if (position == null || !position.move(player)) return;
        var inventory = inventories.get(player.getUUID());
        if (inventory != null) ArenaInventory.restore(player, inventory);
        inventories.remove(player.getUUID());
        if (flush) server.getPlayerList().saveAll();
        data.returns.remove(player.getUUID());
        if (flush) persist();
    }

    private void persist() {
        setDirty();
        server.overworld().getDataStorage().save();
    }

    private void announce() {
        var message = net.minecraft.network.chat.Component.literal("Cyber Arena · " + status());
        for (var id : data.returns.keySet()) {
            var player = server.getPlayerList().getPlayer(id);
            if (player != null) player.displayClientMessage(message, false);
        }
    }

    String status() {
        long left = clock.remainingTicks(now());
        String time = left < 0 ? "" : " · " + (left + 19) / 20 + " с";
        String terrain = terrainFailure == null ? "" : " · " + terrainFailure;
        if (terrainFailure == null && terrainProgress != null && terrainBusy()) {
            terrain = (capture != null ? " · снимок " : " · восстановление ")
                    + terrainProgress.completedBatches() + "/" + terrainProgress.totalBatches();
            if (terrainProgress.waitingFor() != null) terrain += " · загрузка чанка " + terrainProgress.waitingFor();
        }
        return state() + time + (data.name.isEmpty() ? "" : " · " + data.name)
                + (data.bounds == null ? "" : " · " + data.bounds.key)
                + (data.scores.isEmpty() ? "" : " · очки " + data.scores)
                + (data.winner.isEmpty() ? "" : " · победитель " + data.winner) + terrain;
    }

    boolean active() {
        var phase = clock.activePhase();
        return phase == MatchClock.State.PREPARATION || phase == MatchClock.State.ATTACK
                || phase == MatchClock.State.FINISHED;
    }
    boolean terrainBusy() { return capture != null || state() == MatchClock.State.RESETTING; }

    private void waitForChunk(ArenaTerrain.Progress progress) {
        if (progress.waitingFor() == null) return;
        var target = data.bounds.level(server);
        if (target == ticketLevel && progress.waitingFor().equals(ticketChunk)) return;
        releaseChunk();
        ticketLevel = target;
        if (ticketLevel == null) return;
        ticketChunk = progress.waitingFor();
        ticketLevel.getChunkSource().addRegionTicket(SNAPSHOT_TICKET, ticketChunk, 0, ticketChunk);
    }

    private void releaseChunk() {
        if (ticketLevel == null) return;
        ticketLevel.getChunkSource().removeRegionTicket(SNAPSHOT_TICKET, ticketChunk, 0, ticketChunk);
        ticketLevel = null;
        ticketChunk = null;
    }
    boolean participant(ServerPlayer player) {
        return (active() || state() == MatchClock.State.RESETTING) && data.returns.containsKey(player.getUUID());
    }
    boolean protectedAt(ServerLevel level, BlockPos pos) {
        return (active() || capture != null || state() == MatchClock.State.RESETTING)
                && data.bounds != null && data.bounds.contains(level, pos);
    }

    boolean equipmentAllowed(ServerPlayer player, ServerLevel level, BlockPos pos) {
        if (!participant(player) || !protectedAt(level, pos)) return !participant(player) && !protectedAt(level, pos);
        return !wallActive() || data.bounds.horizontal.side(pos.getX(), pos.getZ()) == half(teamOf(player.getUUID()));
    }

    ArenaRegion.Side partition(ServerLevel level, BlockPos pos) {
        return protectedAt(level, pos) ? data.bounds.horizontal.side(pos.getX(), pos.getZ()) : ArenaRegion.Side.OUTSIDE;
    }

    private void display(ServerPlayer player) {
        if (now() % 20 == 0) {
            String team = data.teams.entrySet().stream()
                    .filter(entry -> entry.getValue().members.contains(player.getUUID()))
                    .map(Map.Entry::getKey).findFirst().orElse("");
            player.displayClientMessage(net.minecraft.network.chat.Component.literal(team + " · " + status()), true);
        }
        if (!wallActive() || now() % 10 != 0) return;
        var region = data.bounds.horizontal;
        boolean alongX = region.axis() == ArenaRegion.Axis.X;
        double plane = alongX ? region.minX() + region.width() / 2 : region.minZ() + region.depth() / 2;
        if (Math.abs((alongX ? player.getX() : player.getZ()) - plane) > 16) return;
        int center = alongX ? player.getBlockZ() : player.getBlockX();
        int min = alongX ? region.minZ() : region.minX();
        int max = alongX ? region.maxZ() : region.maxX();
        for (int across = Math.max(min, center - 8); across <= Math.min(max, center + 8); across += 2) {
            for (int y = Math.max(data.bounds.minY, player.getBlockY() - 3);
                    y <= Math.min(data.bounds.maxY, player.getBlockY() + 6); y += 2) {
                player.serverLevel().sendParticles(player, net.minecraft.core.particles.ParticleTypes.END_ROD, false,
                        alongX ? plane : across + .5, y + .5, alongX ? across + .5 : plane,
                        1, 0, 0, 0, 0);
            }
        }
    }

    private boolean legal(ServerPlayer player) {
        var pos = player.blockPosition();
        var level = player.serverLevel();
        return protectedAt(level, pos) && protectedAt(level, pos.above()) && (!wallActive()
                || data.bounds.horizontal.side(pos.getX(), pos.getZ()) == half(teamOf(player.getUUID())));
    }

    void playerTick(ServerPlayer player) {
        if (!data.returns.containsKey(player.getUUID())) return;
        if (state() == MatchClock.State.IDLE) {
            restore(player, true);
            return;
        }
        if (state() == MatchClock.State.RESETTING) return;
        if (!participant(player)) return;
        if (legal(player)) {
            if (player.onGround() && !player.isPassenger()) lastLegal.put(player.getUUID(), Position.of(player));
            display(player);
        } else {
            var team = teamOf(player.getUUID());
            if (team == null) { restore(player, true); return; }
            var back = lastLegal.getOrDefault(player.getUUID(), team.spawn);
            back.move(player);
        }
    }

    void tick() {
        if (capture != null) {
            try {
                var progress = capture.step();
                terrainProgress = progress;
                waitForChunk(progress);
                if (progress.complete()) {
                    capture = null;
                    releaseChunk();
                    startAfterCapture();
                }
            } catch (IOException | IllegalArgumentException error) {
                capture = null;
                releaseChunk();
                pendingTerrainId = null;
                terrainFailure = "Запуск прерван: " + error.getMessage();
            }
            return;
        }
        if (state() == MatchClock.State.RESETTING) {
            if (terrainFailure != null) return;
            if (data.terrainId == null) { finishReset(); return; }
            try {
                if (restoration == null) {
                    var level = data.bounds.level(server);
                    if (level == null) throw new IOException("Измерение арены недоступно");
                    var backup = ArenaTerrain.open(level, data.terrainId)
                            .orElseThrow(() -> new IOException("Снимок арены не найден"));
                    var arena = data.bounds.arena();
                    if (!backup.dimension().equals(arena.dimension()) || !backup.min().equals(arena.cornerA())
                            || !backup.max().equals(arena.cornerB()))
                        throw new IOException("Границы снимка не совпадают с ареной матча");
                    restoration = ArenaTerrain.beginRestore(level, backup);
                }
                var progress = restoration.step();
                terrainProgress = progress;
                waitForChunk(progress);
                if (progress.complete()) finishReset();
            } catch (IOException | IllegalArgumentException error) {
                restoration = null;
                releaseChunk();
                terrainFailure = "Восстановление приостановлено: " + error.getMessage();
            }
            return;
        }
        if (!active()) return;
        var previous = state();
        if (clock.advance(now(), data.attackMinutes * TICKS_PER_MINUTE) != previous) {
            persist();
            announce();
        } else if (now() % 20 == 0) setDirty();
    }
}
