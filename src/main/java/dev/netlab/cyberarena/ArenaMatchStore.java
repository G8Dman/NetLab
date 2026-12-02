package dev.netlab.cyberarena;

import dev.netlab.DeviceEntity;
import dev.netlab.NetLab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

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
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
    private record MatchEvent(long time, String type, String value, String team) {}
    record FlagGrant(String match, String issuedBy, String issuedTo, long started, long delivered,
                     boolean redeemed, String flagKey) {}
    private static final class Availability {
        int passed;
        int failed;
        int outage;
        boolean available;
    }
    private static final class Data {
        String name = "";
        String matchId = "";
        String webToken = UUID.randomUUID().toString();
        final Map<String, Station> stations = new LinkedHashMap<>();
        Station central;
        final Map<Long, String> constructed = new LinkedHashMap<>();
        final Map<String, FlagGrant> flags = new LinkedHashMap<>();
        final Map<String, String> centralFlags = new LinkedHashMap<>();
        final Map<String, Integer> scores = new LinkedHashMap<>();
        final Set<String> deniedEquipment = new java.util.TreeSet<>();
        final List<MatchEvent> events = new ArrayList<>();
        String winner = "";
        String finishReason = "";
        long started;
        long finished;
        int slaSeconds = 60;
        int slaIntervalSeconds = 10;
        int networkPoints = 100;
        int servicePoints = 150;
        int flagPoints = 300;
        int downtimePenalty = 10;
        boolean drawOnTimeout;
        final Set<String> serviceAccess = new java.util.HashSet<>();
        final Map<String, Availability> availability = new LinkedHashMap<>();
        Bounds bounds;
        final Map<String, Team> teams = new LinkedHashMap<>();
        final Map<UUID, Position> returns = new LinkedHashMap<>();
        int teamSize = 3;
        int preparationMinutes = 30;
        int attackMinutes = 45;
        String terrainId;
        String cableSnapshot;
        boolean recoverKitOnJoin;
        MatchClock.Snapshot clock;
    }

    private final MinecraftServer server;
    private Data data = new Data();
    private final Map<UUID, CompoundTag> inventories = new LinkedHashMap<>();
    private MatchClock clock = new MatchClock();
    private final Map<UUID, Position> lastLegal = new LinkedHashMap<>();
    private final Set<String> pendingFlagRequests = new java.util.HashSet<>();
    private long nextSlaCheck;
    private long slaRound;
    private ArenaTerrain.Capture capture;
    private String pendingTerrainId;
    private ArenaTerrain.Restore restoration;
    private String terrainFailure;
    private ArenaTerrain.Progress terrainProgress;
    private ServerLevel ticketLevel;
    private ChunkPos ticketChunk;
    private ServerLevel centralTicketLevel;
    private ChunkPos centralTicketChunk;

    private ArenaMatchStore(MinecraftServer server) { this.server = server; }

    MinecraftServer server() { return server; }
    long startedAt() { return data.started; }
    String matchId() { return data.matchId; }
    String teamName(UUID player) {
        return data.teams.entrySet().stream().filter(entry -> entry.getValue().members.contains(player))
                .map(Map.Entry::getKey).findFirst().orElse(null);
    }
    Station station(String team, String role) {
        return data.stations.get(team + ":" + role);
    }

    List<Station> stationsForWeb() {
        var stations = new ArrayList<>(data.stations.values());
        if (data.central != null) stations.add(data.central);
        return List.copyOf(stations);
    }
    Map<String, Integer> scores() { return java.util.Collections.unmodifiableMap(data.scores); }
    int slaSeconds() { return data.slaSeconds; }
    String webToken() { return data.webToken; }
    Map<UUID, String> webRoster() {
        var roster = new LinkedHashMap<UUID, String>();
        data.teams.forEach((name, team) -> team.members.forEach(player -> roster.put(player, name)));
        return Map.copyOf(roster);
    }

    void revokeWebAccess() {
        data.webToken = UUID.randomUUID().toString();
        ArenaWebAccess.clear();
        persist();
        ArenaWeb.refreshAccess(server);
    }
    ArenaMaps.ArenaMap arena() { return data.bounds == null ? null : data.bounds.arena(); }

    Map<String, Object> webSnapshot() {
        var result = new LinkedHashMap<String, Object>();
        result.put("match", data.name); result.put("phase", state().name());
        result.put("wall", wallActive());
        result.put("remainingSeconds", Math.max(0, clock.remainingTicks(now()) / 20));
        result.put("teams", List.copyOf(data.teams.keySet())); result.put("scores", Map.copyOf(data.scores));
        result.put("winner", data.winner); result.put("slaSeconds", data.slaSeconds);
        result.put("slaIntervalSeconds", data.slaIntervalSeconds);
        result.put("arena", data.bounds == null ? "" : data.bounds.key);
        var sla = new LinkedHashMap<String, Map<String, Object>>();
        data.availability.forEach((team, value) -> sla.put(team, Map.of(
                "passed", value.passed, "failed", value.failed, "downtimeSeconds", value.failed * (long) data.slaIntervalSeconds,
                "percent", value.passed * 100.0 / Math.max(1, value.passed + value.failed), "available", value.available)));
        result.put("availability", sla);
        var flags = new LinkedHashMap<String, String>();
        for (String team : data.teams.keySet()) {
            if (!data.centralFlags.containsKey(team)) continue;
            String status = "at-central";
            for (var grant : data.flags.values()) {
                if (!team.equals(grant.issuedBy()) || !data.matchId.equals(grant.match())
                        || !Objects.equals(data.centralFlags.get(team), grant.flagKey())) continue;
                if (grant.redeemed()) { status = "submitted"; break; }
                status = "recorded";
            }
            flags.put(team, status);
        }
        result.put("flagStatus", flags);
        return result;
    }

    Map<String, Object> report() {
        var result = new LinkedHashMap<String, Object>(webSnapshot());
        if (!data.finishReason.isEmpty()) result.put("phase", MatchClock.State.FINISHED.name());
        result.put("matchId", data.matchId);
        result.put("reason", data.finishReason);
        result.put("startedAt", data.started);
        result.put("finishedAt", data.finished);
        result.put("durationSeconds", data.finished == 0 ? 0 : (data.finished - data.started) / 1000);
        var participants = new LinkedHashMap<String, List<Map<String, Object>>>();
        data.teams.forEach((team, value) -> participants.put(team, value.members.stream().map(id -> {
            var profile = server.getProfileCache() == null ? null : server.getProfileCache().get(id).orElse(null);
            var online = server.getPlayerList().getPlayer(id);
            return Map.<String, Object>of("id", id.toString(),
                    "name", online != null ? online.getGameProfile().getName() : profile != null ? profile.getName() : id.toString(),
                    "online", online != null);
        }).toList()));
        result.put("participants", participants);
        result.put("flagsIssued", data.flags.size());
        result.put("flagsRedeemed", data.flags.values().stream().filter(FlagGrant::redeemed).count());
        result.put("events", List.copyOf(data.events));
        result.put("telemetry", ArenaTelemetry.snapshot());
        return result;
    }

    String export() {
        if (data.finishReason.isEmpty() || data.matchId.isEmpty()) throw new IllegalArgumentException("Сначала заверши матч");
        return "Запущен экспорт JSON, CSV и HTML в " + ArenaReport.export(this);
    }

    private void saveResult(String reason) {
        data.finishReason = reason;
        data.finished = System.currentTimeMillis();
        event("finish", reason, data.winner);
        persist();
        ArenaReport.export(this);
    }

    private void event(String type, String value, String team) {
        if (data.events.size() >= 256) data.events.removeFirst();
        data.events.add(new MatchEvent(System.currentTimeMillis(), type, value, team));
        setDirty();
    }

    private void phaseEvent() { event("phase", state().name(), ""); }

    static ArenaMatchStore get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new Factory<>(() -> new ArenaMatchStore(server),
                        (tag, registries) -> fromSave(server, tag), null), DATA_ID);
    }

    static ArenaMatchStore fromSave(MinecraftServer server, CompoundTag tag) {
        var store = new ArenaMatchStore(server);
        store.data = JSON.fromJson(StoredJson.get(tag, "match"), Data.class);
        var savedInventories = tag.getCompound("inventories");
        for (String key : savedInventories.getAllKeys())
            store.inventories.put(UUID.fromString(key), savedInventories.getCompound(key));
        store.clock = MatchClock.restore(store.data.clock, store.now());
        return store;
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
        phaseEvent();
        setDirty();
    }

    void select(ArenaMaps.ArenaMap map) {
        require(MatchClock.State.LOBBY);
        Bounds next = Bounds.of(map);
        if (next.equals(data.bounds)) return;
        data.bounds = next;
        for (var team : data.teams.values()) team.spawn = null;
        data.stations.clear();
        data.central = null;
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
        remove(player.getUUID());
    }

    void remove(UUID player) {
        require(MatchClock.State.LOBBY);
        var previous = teamOf(player);
        if (previous != null) {
            previous.members.remove(player);
            setDirty();
        }
    }

    Map<String, Object> webConfiguration() {
        var rules = new ArenaWebConfig.Rules(data.teamSize, data.preparationMinutes, data.attackMinutes,
                data.slaSeconds, data.slaIntervalSeconds, data.networkPoints, data.servicePoints, data.flagPoints,
                data.downtimePenalty, data.drawOnTimeout ? "draw" : "score");
        var teams = data.teams.entrySet().stream().map(entry -> Map.of("name", entry.getKey(),
                "members", entry.getValue().members.stream().map(this::webPlayer).toList())).toList();
        var spawns = new ArrayList<Map<String, Object>>();
        data.teams.forEach((name, team) -> {
            if (team.spawn != null) spawns.add(webPosition(name, "spawn", team.spawn.block()));
        });
        return Map.of("arena", data.bounds == null ? "" : data.bounds.key, "rules", rules,
                "teams", teams, "spawns", List.copyOf(spawns), "denied", List.copyOf(data.deniedEquipment),
                "stations", stationsForWeb().stream().map(station -> webPosition(station.team(), station.role(),
                        BlockPos.of(station.position()))).toList());
    }

    private Map<String, String> webPlayer(UUID id) {
        var online = server.getPlayerList().getPlayer(id);
        var cache = server.getProfileCache();
        String name = online != null ? online.getGameProfile().getName()
                : cache == null ? id.toString() : cache.get(id).map(profile -> profile.getName()).orElse(id.toString());
        return Map.of("id", id.toString(), "name", name);
    }

    private static Map<String, Object> webPosition(String team, String role, BlockPos pos) {
        return Map.of("team", team, "role", role, "x", pos.getX(), "y", pos.getY(), "z", pos.getZ());
    }

    ServerLevel webArenaLevel() {
        var level = data.bounds == null ? null : data.bounds.level(server);
        if (level == null) throw new IllegalArgumentException("Сначала выбери загруженную арену");
        return level;
    }

    void webRules(ArenaWebConfig.Rules rules) {
        size(rules.teamSize());
        data.preparationMinutes = rules.preparation();
        data.attackMinutes = rules.attack();
        data.slaSeconds = rules.slaThreshold();
        data.slaIntervalSeconds = rules.slaInterval();
        data.networkPoints = rules.networkPoints();
        data.servicePoints = rules.servicePoints();
        data.flagPoints = rules.flagPoints();
        data.downtimePenalty = rules.outagePoints();
        data.drawOnTimeout = rules.timeout().equals("draw");
        setDirty();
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

    void equipment(net.minecraft.resources.ResourceLocation id, boolean allowed) {
        require(MatchClock.State.LOBBY);
        var item = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id);
        if (!ArenaBagItem.catalog().contains(item))
            throw new IllegalArgumentException("Предмет не входит в каталог NetLab: " + id);
        if (allowed) data.deniedEquipment.remove(id.toString());
        else data.deniedEquipment.add(id.toString());
        setDirty();
    }

    String equipmentStatus() {
        return data.deniedEquipment.isEmpty() ? "Доступен весь каталог снаряжения"
                : "Ограничения матча: " + String.join(", ", data.deniedEquipment);
    }

    boolean equipmentPermitted(Item item) {
        return !data.deniedEquipment.contains(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item).toString());
    }

    boolean cableModePermitted(String mode) {
        if (mode.equals("power")) return equipmentPermitted(NetLab.POWER_CABLE.get());
        var builtIn = NetLab.CABLE_ITEMS.get(mode);
        if (builtIn != null) return equipmentPermitted(builtIn.get());
        for (String id : data.deniedEquipment) {
            var item = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(ResourceLocation.parse(id));
            if (item instanceof dev.netlab.CableItem cable && cable.cableType.equals(mode)) return false;
        }
        return true;
    }

    void slaInterval(int seconds) {
        require(MatchClock.State.LOBBY);
        data.slaIntervalSeconds = seconds;
        setDirty();
    }

    void points(String event, int amount) {
        require(MatchClock.State.LOBBY);
        switch (event) {
            case "network" -> data.networkPoints = amount;
            case "service" -> data.servicePoints = amount;
            case "flag" -> data.flagPoints = amount;
            case "outage" -> data.downtimePenalty = amount;
            default -> throw new IllegalArgumentException("Событие: network, service, flag или outage");
        }
        setDirty();
    }

    void timeoutOutcome(boolean draw) {
        require(MatchClock.State.LOBBY);
        data.drawOnTimeout = draw;
        setDirty();
    }

    void station(String team, String role, ServerPlayer player, BlockPos pos) {
        station(team, role, player.serverLevel(), pos);
    }

    void station(String team, String role, ServerLevel level, BlockPos pos) {
        require(MatchClock.State.LOBBY);
        var side = half(team(team));
        if (!Set.of("access", "submit", "service").contains(role))
            throw new IllegalArgumentException("Роль: access, service или submit");
        if (data.bounds == null || !data.bounds.contains(level, pos)
                || data.bounds.horizontal.side(pos.getX(), pos.getZ()) != side)
            throw new IllegalArgumentException("Станция должна быть на половине своей команды");
        var station = new Station(level.dimension().location().toString(), pos.asLong(), team, role);
        if (data.stations.values().stream().anyMatch(existing -> !existing.role().equals(role) && atStation(existing, level, pos)))
            throw new IllegalArgumentException("Назначь отдельный блок для каждой роли");
        if (!stationReady(station)) throw new IllegalArgumentException(role.equals("submit")
                ? "Смотри на командный CTF-сервер" : "Смотри на компьютер NetLab");
        data.stations.put(team + ":" + role, station);
        setDirty();
    }

    void central(ServerPlayer player, BlockPos pos) {
        central(player.serverLevel(), pos);
    }

    void central(ServerLevel level, BlockPos pos) {
        require(MatchClock.State.LOBBY);
        if (data.bounds == null || data.bounds.level(server) != level || data.bounds.contains(level, pos)
                || data.bounds.horizontal.contains(pos.getX(), pos.getZ())
                || !level.hasChunkAt(pos) || !level.getBlockState(pos).is(NetLab.CTF_CENTRAL_SERVER.get()))
            throw new IllegalArgumentException("Поставь центральный CTF-сервер за горизонтальной границей арены в том же измерении");
        data.central = new Station(level.dimension().location().toString(), pos.asLong(), "", "central");
        setDirty();
    }

    void removeEndpoint(ServerPlayer player, BlockPos pos) {
        require(MatchClock.State.LOBBY);
        if (!data.stations.values().removeIf(station -> !station.role().equals("submit")
                && atStation(station, player.serverLevel(), pos)))
            throw new IllegalArgumentException("На этом блоке нет точки подключения или SLA-службы");
        setDirty();
    }

    boolean currentCompetitionItem(String match) {
        return (state() == MatchClock.State.PREPARATION || state() == MatchClock.State.ATTACK
                || state() == MatchClock.State.PAUSED || state() == MatchClock.State.FINISHED)
                && match.equals(data.matchId);
    }

    private ServerLevel stationLevel(Station station) {
        return server.getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(station.dimension())));
    }

    private boolean stationReady(Station station) {
        if (station == null) return false;
        var level = stationLevel(station);
        var pos = BlockPos.of(station.position());
        if (level == null || !level.hasChunkAt(pos)) return false;
        return switch (station.role()) {
            case "central" -> level.getBlockState(pos).is(NetLab.CTF_CENTRAL_SERVER.get())
                    && level.getBlockEntity(pos) instanceof DeviceEntity host
                    && host.bayDevice(0) != null && host.bayDevice(1) != null;
            case "submit" -> level.getBlockState(pos).is(NetLab.CTF_TEAM_SERVER.get());
            case "access", "service" -> level.getBlockEntity(pos) instanceof DeviceEntity device
                    && device.bayDevice(0) != null && device.bayDevice(0).kind.equals("pc");
            default -> false;
        };
    }

    boolean centralReady() { return stationReady(data.central); }

    boolean centralAt(ServerLevel level, BlockPos pos) { return atStation(data.central, level, pos); }

    dev.netlab.api.ApplicationTransport.Endpoint centralEndpoint(String team) {
        var host = ArenaGameService.device(this, data.central);
        if (host == null || !host.getBlockState().is(NetLab.CTF_CENTRAL_SERVER.get())) return null;
        return new dev.netlab.api.ApplicationTransport.Endpoint(host, half(team(team)) == ArenaRegion.Side.A ? 0 : 1);
    }

    boolean centralBackhaul(ServerLevel level, dev.netlab.core.Network.Endpoint local, dev.netlab.core.Network.Endpoint remote) {
        if (!active() || data.central == null || local.port() != 0) return false;
        var host = ArenaGameService.device(this, data.central);
        var peer = dev.netlab.Simulation.entity(level, remote.device());
        if (host == null || host.getLevel() != level || peer == null || !data.bounds.contains(level, peer.getBlockPos())) return false;
        var pos = peer.getBlockPos();
        int side = data.bounds.horizontal.side(pos.getX(), pos.getZ()) == ArenaRegion.Side.A ? 0 : 1;
        var cable = host.links.get(side * 128);
        return host.slotId(side) == local.device() && cable != null && cable.pos() == pos.asLong()
                && cable.port() == dev.netlab.Simulation.encoded(level, remote);
    }

    void centralIp(String team, String address, String mask, String gateway) {
        require(MatchClock.State.LOBBY);
        var endpoint = centralEndpoint(team);
        if (endpoint == null || endpoint.device() == null) throw new IllegalArgumentException("Назначь и загрузи центральный CTF-сервер");
        long numeric = dev.netlab.core.Device.ip(address);
        dev.netlab.core.Device.mask(mask);
        if (numeric == 0 || numeric == 0xffffffffL) throw new IllegalArgumentException("Укажи адрес самого интерфейса");
        if (!gateway.isEmpty() && (!dev.netlab.core.Device.same(address, gateway, mask)
                || dev.netlab.core.Device.ip(gateway) == numeric))
            throw new IllegalArgumentException("Укажи отдельный шлюз в подсети интерфейса");
        var other = endpoint.host().bayDevice(1 - endpoint.slot());
        if (!other.ports.getFirst().ip.isBlank() && dev.netlab.core.Device.ip(other.ports.getFirst().ip) == numeric)
            throw new IllegalArgumentException("Интерфейсам центрального сервера нужны разные адреса");
        var port = endpoint.device().ports.getFirst();
        port.ip = dev.netlab.core.Addressing.ip(numeric);
        port.mask = dev.netlab.core.Addressing.ip(dev.netlab.core.Device.mask(mask));
        endpoint.device().gateway = gateway.isEmpty() ? "" : dev.netlab.core.Addressing.ip(dev.netlab.core.Device.ip(gateway));
        endpoint.host().changed();
    }

    String centralStatus() {
        if (!centralReady()) return "Центральный CTF-сервер не назначен или выгружен";
        var list = new ArrayList<String>();
        for (String name : data.teams.keySet()) {
            var endpoint = centralEndpoint(name);
            var port = endpoint.device().ports.getFirst();
            list.add((endpoint.slot() == 0 ? "A" : "B") + " · " + name + " · "
                    + (port.ip.isBlank() ? "IP не задан" : port.ip + " / " + port.mask
                    + (endpoint.device().gateway.isBlank() ? "" : " · шлюз " + endpoint.device().gateway))
                    + " · " + (endpoint.host().links.containsKey(endpoint.slot() * 128) ? "кабель подключён" : "нет кабеля"));
        }
        return list.isEmpty() ? "Сначала создай команды" : String.join("\n", list);
    }

    private boolean atStation(Station station, ServerLevel level, BlockPos pos) {
        return station != null && station.position() == pos.asLong()
                && station.dimension().equals(level.dimension().location().toString());
    }

    boolean accessAt(ServerPlayer player, BlockPos pos) {
        return atStation(station(teamName(player.getUUID()), "access"), player.serverLevel(), pos);
    }

    boolean canOpenSubmit(ServerPlayer player, BlockPos pos) {
        var station = station(teamName(player.getUUID()), "submit");
        return participant(player) && active() && atStation(station, player.serverLevel(), pos)
                && stationReady(station) && pos.distToCenterSqr(player.position()) <= 36;
    }

    boolean fixedStation(ServerLevel level, BlockPos pos) {
        return (active() || terrainBusy()) && (atStation(data.central, level, pos)
                || data.stations.values().stream().anyMatch(station -> atStation(station, level, pos)));
    }

    boolean enemyRecordedFlag(String team) {
        return team != null && data.flags.values().stream().anyMatch(grant -> team.equals(grant.issuedBy()));
    }

    boolean hasRecordedFlag(String team) {
        return data.flags.values().stream().anyMatch(grant -> team.equals(grant.issuedTo()));
    }

    boolean beginFlagRequest(String team) { return pendingFlagRequests.add(team); }
    void endFlagRequest(String team) { pendingFlagRequests.remove(team); }

    void issue(String id, FlagGrant grant) {
        if (!hasRecordedFlag(grant.issuedTo())) {
            data.scores.merge(grant.issuedTo(), data.flagPoints, Integer::sum);
            event("recorded", "", grant.issuedTo());
        }
        data.flags.values().removeIf(previous -> previous.issuedTo().equals(grant.issuedTo()));
        data.flags.put(id, grant);
        persist();
    }

    void serviceAccessed(String team) {
        if (data.serviceAccess.add(team)) {
            data.scores.merge(team, data.servicePoints, Integer::sum);
            event("service", "", team);
        }
    }

    String centralFlagKey(String team) { return data.centralFlags.get(team); }

    private ArenaRegion.Side half(Team team) {
        return data.teams.values().iterator().next() == team ? ArenaRegion.Side.A : ArenaRegion.Side.B;
    }

    private boolean clearSpawn(Team team, Position spawn, ServerLevel level) {
        BlockPos pos = spawn.block();
        return data.bounds != null && data.bounds.contains(level, pos)
                && data.bounds.contains(level, pos.above())
                && data.bounds.horizontal.side(pos.getX(), pos.getZ()) == half(team)
                && level.getWorldBorder().isWithinBounds(pos)
                && level.hasChunkAt(pos)
                && level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                && level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty()
                && level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), net.minecraft.core.Direction.UP);
    }

    void spawn(String name, ServerPlayer player) {
        spawnAt(name, player.serverLevel(), player.blockPosition(), player.getYRot(), player.getXRot());
    }

    void spawnAt(String name, ServerLevel level, BlockPos pos, float yaw, float pitch) {
        require(MatchClock.State.LOBBY);
        var team = team(name);
        var spawn = new Position(level.dimension().location().toString(), pos.getX() + .5,
                pos.getY(), pos.getZ() + .5, yaw, pitch);
        if (!clearSpawn(team, spawn, level))
            throw new IllegalArgumentException("Выбери свободное место с опорой на половине команды");
        team.spawn = spawn;
        setDirty();
    }

    void start() {
        require(MatchClock.State.LOBBY);
        startingPlayers();
        for (String name : data.teams.keySet())
            if (!stationReady(station(name, "access")) || !stationReady(station(name, "service")) || !stationReady(station(name, "submit")))
                throw new IllegalArgumentException("Проверь компьютеры access и service, а также CTF-сервер команды " + name);
        if (!centralReady()) throw new IllegalArgumentException("Назначь центральный CTF-сервер и загрузи его чанк");
        for (String name : data.teams.keySet()) {
            var endpoint = centralEndpoint(name);
            var host = endpoint.host();
            var peer = host.links.get(endpoint.slot() * 128);
            var level = (ServerLevel) host.getLevel();
            BlockPos peerPos = peer == null ? null : BlockPos.of(peer.pos());
            if (endpoint.device().ports.getFirst().ip.isBlank() || peer == null || !data.bounds.contains(level, peerPos)
                    || data.bounds.horizontal.side(peerPos.getX(), peerPos.getZ()) != half(team(name))
                    || !level.hasChunkAt(peerPos) || !(level.getBlockEntity(peerPos) instanceof DeviceEntity other)) {
                throw new IllegalArgumentException("Настрой IP центрального сервера и подключи порт к половине команды " + name);
            }
            var back = other.links.get(peer.port());
            int centralPort = endpoint.slot() * 128;
            if (back == null || back.pos() != host.getBlockPos().asLong() || back.port() != centralPort
                    || !back.circuit().equals(peer.circuit()) || !other.hasPort(peer.port())
                    || !dev.netlab.CableInventory.active(host, centralPort, peer.pos(), peer.port(), false, peer.circuit()))
                throw new IllegalArgumentException("Проверь оба конца кабеля центрального сервера команды " + name);
        }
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
        var level = data.bounds.level(server);
        data.cableSnapshot = dev.netlab.CableInventory.snapshotArena(level, pos -> data.bounds.contains(level, pos));
        data.terrainId = pendingTerrainId;
        data.matchId = UUID.randomUUID().toString();
        data.started = System.currentTimeMillis();
        data.recoverKitOnJoin = true;
        pendingFlagRequests.clear();
        for (String name : data.teams.keySet()) {
            data.scores.put(name, 0);
            data.availability.put(name, new Availability());
            data.centralFlags.put(name, UUID.randomUUID().toString());
        }
        for (var player : entrants.keySet()) {
            data.returns.put(player.getUUID(), Position.of(player));
            inventories.put(player.getUUID(), ArenaInventory.capture(player));
        }
        clock.transition(MatchClock.State.PREPARATION, now(), data.preparationMinutes * TICKS_PER_MINUTE);
        phaseEvent();
        nextSlaCheck = now() + data.slaIntervalSeconds * 20L;
        persist();
        entrants.keySet().forEach(this::giveMatchKit);
        for (var entry : entrants.entrySet()) {
            if (!entry.getValue().move(entry.getKey())) {
                reset();
                throw new IllegalArgumentException("Телепортация на арену отменена");
            }
        }
        server.getPlayerList().saveAll();
        announce();
    }

    private void giveMatchKit(ServerPlayer player) {
        ArenaInventory.giveKit(player, this::equipmentPermitted);
        ArenaInventory.markMatch(player, data.matchId);
    }

    void pause() { clock.pause(now()); phaseEvent(); persist(); announce(); }
    void resume() { clock.resume(now()); phaseEvent(); persist(); announce(); }
    void next() {
        var previous = state();
        if (state() == MatchClock.State.PREPARATION)
            clock.transition(MatchClock.State.ATTACK, now(), data.attackMinutes * TICKS_PER_MINUTE);
        else if (state() == MatchClock.State.ATTACK) clock.transition(MatchClock.State.FINISHED, now());
        else throw new IllegalArgumentException("Переключать фазу можно в PREPARATION и ATTACK");
        phaseEvent();
        phaseScoring(previous);
        persist();
        announce();
    }

    void reset() {
        if (state() == MatchClock.State.IDLE) throw new IllegalArgumentException("Нет матча для сброса");
        capture = null;
        releaseChunk();
        releaseCentral();
        pendingTerrainId = null;
        terrainFailure = null;
        terrainProgress = null;
        if (state() == MatchClock.State.PAUSED) clock.resume(now());
        if (state() != MatchClock.State.RESETTING) {
            clock.transition(MatchClock.State.RESETTING, now());
            phaseEvent();
        }
        persist();
        if (data.terrainId == null) finishReset();
    }

    private void finishReset() {
        releaseChunk();
        if (data.terrainId != null) {
            // Keep the durable RESETTING record until restored chunks have reached disk.
            var level = data.bounds.level(server);
            if (data.cableSnapshot != null)
                dev.netlab.CableInventory.restoreArena(level, pos -> data.bounds.contains(level, pos), data.cableSnapshot);
            level.getChunkSource().save(true);
            level.getDataStorage().save();
        }
        for (var id : new ArrayList<>(data.returns.keySet())) {
            var player = server.getPlayerList().getPlayer(id);
            if (player != null) restore(player, false);
        }
        server.getPlayerList().saveAll();
        lastLegal.clear();
        data.terrainId = null;
        data.cableSnapshot = null;
        restoration = null;
        terrainProgress = null;
        clock.transition(MatchClock.State.IDLE, now());
        phaseEvent();
        persist();
    }

    String submit(ServerPlayer player, BlockPos pos, ItemStack stack) {
        if (state() != MatchClock.State.ATTACK) throw new IllegalArgumentException("Сдавать флаг можно только в фазе ATTACK");
        String team = teamName(player.getUUID());
        if (!canOpenSubmit(player, pos)) throw new IllegalArgumentException("Используй сервер своей команды");
        if (!stack.is(NetLab.CTF_FLASH.get())) throw new IllegalArgumentException("Вставь флешку CTF");
        String id = stack.getOrDefault(NetLab.CONFIGURATION.get(), new CompoundTag()).getString("ctfGrant");
        var grant = data.flags.get(id);
        if (id.isBlank() || grant == null || grant.redeemed() || !grant.match().equals(data.matchId)
                || !grant.issuedTo().equals(team) || grant.issuedBy().equals(team) || grant.flagKey() == null
                || !grant.flagKey().equals(data.centralFlags.get(grant.issuedBy())))
            throw new IllegalArgumentException("Флешка не содержит действительный флаг для этой команды");
        data.flags.put(id, new FlagGrant(grant.match(), grant.issuedBy(), grant.issuedTo(), grant.started(),
                grant.delivered(), true, grant.flagKey()));
        data.winner = team;
        stack.shrink(1);
        clock.transition(MatchClock.State.FINISHED, now());
        saveResult("flag");
        announce();
        return "Флаг принят. Победила команда " + team;
    }

    void stop() {
        if (state() == MatchClock.State.PAUSED) clock.resume(now());
        if (state() != MatchClock.State.PREPARATION && state() != MatchClock.State.ATTACK)
            throw new IllegalArgumentException("Для завершения нужен запущенный матч");
        clock.transition(MatchClock.State.FINISHED, now());
        saveResult("stopped");
        announce();
    }

    void forfeit(String losingTeam) {
        team(losingTeam);
        var phase = state();
        if (phase != MatchClock.State.PREPARATION && phase != MatchClock.State.ATTACK && phase != MatchClock.State.PAUSED)
            throw new IllegalArgumentException("Для технического поражения нужен запущенный матч");
        String winningTeam = data.teams.keySet().stream().filter(name -> !name.equals(losingTeam)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Для технического поражения нужны две команды"));
        if (phase == MatchClock.State.PAUSED) clock.resume(now());
        data.winner = winningTeam;
        clock.transition(MatchClock.State.FINISHED, now());
        saveResult("forfeit");
        announce();
    }

    private void phaseScoring(MatchClock.State previous) {
        if (previous == MatchClock.State.PREPARATION && state() == MatchClock.State.ATTACK) {
            data.availability.forEach((name, value) -> {
                if (value.available) data.scores.merge(name, data.networkPoints, Integer::sum);
            });
        } else if (previous == MatchClock.State.ATTACK && state() == MatchClock.State.FINISHED && data.winner.isEmpty()) {
            var ranking = data.scores.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).toList();
            if (!data.drawOnTimeout && ranking.size() > 1 && ranking.get(0).getValue() > ranking.get(1).getValue())
                data.winner = ranking.get(0).getKey();
            saveResult(data.winner.isEmpty() ? "draw" : "score");
        }
    }

    private void scheduleSla() {
        var phase = state();
        if ((phase != MatchClock.State.PREPARATION && phase != MatchClock.State.ATTACK) || now() < nextSlaCheck) return;
        nextSlaCheck = now() + data.slaIntervalSeconds * 20L;
        long round = ++slaRound;
        String id = data.matchId;
        for (String team : data.teams.keySet()) {
            ArenaGameService.probe(this, team).whenComplete((reachable, error) -> {
                if (!id.equals(data.matchId) || round != slaRound || state() != phase) return;
                var availability = data.availability.computeIfAbsent(team, ignored -> new Availability());
                boolean available = error == null && Boolean.TRUE.equals(reachable);
                if (availability.passed + availability.failed == 0 || available != availability.available)
                    event("sla", available ? "available" : "unavailable", team);
                availability.available = available;
                if (availability.available) {
                    availability.passed++;
                    availability.outage = 0;
                } else {
                    availability.failed++;
                    int previousPenalty = outagePenalty(availability.outage);
                    availability.outage += data.slaIntervalSeconds;
                    int penalty = outagePenalty(availability.outage) - previousPenalty;
                    if (penalty > 0) data.scores.merge(team, -penalty, Integer::sum);
                }
                setDirty();
            });
        }
    }

    private int outagePenalty(int seconds) {
        int billableMinutes = Math.max(0, seconds / 60 - (data.slaSeconds - 1) / 60);
        return billableMinutes * data.downtimePenalty;
    }

    private void restore(ServerPlayer player, boolean flush) {
        var position = data.returns.get(player.getUUID());
        if (position == null || !position.move(player)) return;
        var inventory = inventories.get(player.getUUID());
        if (inventory != null) ArenaInventory.restore(player, inventory);
        ArenaInventory.markMatch(player, "");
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

    private void updateCentralTicket() {
        if (data.central == null || (!active() && capture == null)) {
            releaseCentral();
            return;
        }
        if (centralTicketLevel != null) return;
        centralTicketLevel = stationLevel(data.central);
        if (centralTicketLevel == null) return;
        centralTicketChunk = new ChunkPos(BlockPos.of(data.central.position()));
        centralTicketLevel.getChunkSource().addRegionTicket(SNAPSHOT_TICKET, centralTicketChunk, 1, centralTicketChunk);
    }

    private void releaseCentral() {
        if (centralTicketLevel == null) return;
        centralTicketLevel.getChunkSource().removeRegionTicket(SNAPSHOT_TICKET, centralTicketChunk, 1, centralTicketChunk);
        centralTicketLevel = null;
        centralTicketChunk = null;
    }
    boolean participant(ServerPlayer player) {
        return (active() || state() == MatchClock.State.RESETTING) && data.returns.containsKey(player.getUUID());
    }
    boolean protectedAt(ServerLevel level, BlockPos pos) {
        return (active() || capture != null || state() == MatchClock.State.RESETTING)
                && data.bounds != null && data.bounds.contains(level, pos);
    }

    boolean equipmentAllowed(ServerPlayer player, ServerLevel level, BlockPos pos) {
        if ((active() || terrainBusy()) && centralAt(level, pos)) return false;
        if (!participant(player) || !protectedAt(level, pos)) return !participant(player) && !protectedAt(level, pos);
        return (state() == MatchClock.State.PREPARATION || state() == MatchClock.State.ATTACK)
                && data.bounds.horizontal.side(pos.getX(), pos.getZ()) == half(teamOf(player.getUUID()));
    }

    boolean mayDisconnect(ServerPlayer player, dev.netlab.DeviceEntity device, int port, boolean power) {
        var level = (ServerLevel) device.getLevel();
        if (!equipmentAllowed(player, level, device.getBlockPos())) return false;
        var energy = power ? device.powerLinks.get(port) : null;
        var cable = power ? null : device.links.get(port);
        if (energy == null && cable == null) return true;
        return equipmentAllowed(player, level, BlockPos.of(power ? energy.pos() : cable.pos()));
    }

    boolean canBuild(ServerPlayer player, ServerLevel level, BlockPos pos) {
        return (state() == MatchClock.State.PREPARATION || state() == MatchClock.State.ATTACK)
                && participant(player) && equipmentAllowed(player, level, pos);
    }

    void rememberPlacement(ServerPlayer player, BlockPos pos) {
        data.constructed.put(pos.asLong(), teamName(player.getUUID()));
        setDirty();
    }

    boolean mayBreak(ServerPlayer player, ServerLevel level, BlockPos pos) {
        String team = teamName(player.getUUID());
        return team != null && canBuild(player, level, pos) && !fixedStation(level, pos)
                && team.equals(data.constructed.get(pos.asLong()));
    }

    ArenaRegion.Side partition(ServerLevel level, BlockPos pos) {
        return protectedAt(level, pos) ? data.bounds.horizontal.side(pos.getX(), pos.getZ()) : ArenaRegion.Side.OUTSIDE;
    }

    private void display(ServerPlayer player) {
        if (now() % 20 == 0) {
            String team = teamName(player.getUUID());
            var availability = data.availability.get(team);
            String sla = availability == null || availability.passed + availability.failed == 0 ? "ожидает замера"
                    : Math.round(100.0 * availability.passed / (availability.passed + availability.failed)) + "%";
            String flag = enemyRecordedFlag(team) ? "соперник записал" : "на сервере";
            player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                    team + " · " + status() + " · SLA " + sla + " · флаг " + flag), true);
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
        if (data.recoverKitOnJoin && !ArenaInventory.hasMatchKit(player, data.matchId)) {
            var team = teamOf(player.getUUID());
            if (team == null) { restore(player, true); return; }
            if (!team.spawn.move(player)) return;
            giveMatchKit(player);
            server.getPlayerList().saveAll();
        }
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
        updateCentralTicket();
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
            phaseEvent();
            phaseScoring(previous);
            persist();
            announce();
        } else if (now() % 20 == 0) setDirty();
        scheduleSla();
    }
}
