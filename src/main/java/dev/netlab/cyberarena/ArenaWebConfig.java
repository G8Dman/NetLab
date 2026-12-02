package dev.netlab.cyberarena;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

final class ArenaWebConfig {
    record Rules(int teamSize, int preparation, int attack, int slaThreshold, int slaInterval,
                 int networkPoints, int servicePoints, int flagPoints, int outagePoints, String timeout) {}

    private ArenaWebConfig() {}

    private static class Equipment {
        private static final List<String> IDS = ArenaBagItem.catalog().stream()
                .map(item -> BuiltInRegistries.ITEM.getKey(item).toString()).sorted().toList();
    }

    static Map<String, Object> snapshot(ArenaMatchStore match) {
        var config = new HashMap<>(match.webConfiguration());
        config.put("arenas", ArenaMaps.get(match.server()).all().stream().map(ArenaMaps.ArenaMap::key).toList());
        config.put("players", match.server().getPlayerList().getPlayers().stream()
                .map(player -> Map.of("id", player.getUUID().toString(), "name", player.getGameProfile().getName())).toList());
        config.put("equipment", Equipment.IDS);
        return Map.copyOf(config);
    }

    static Consumer<ArenaMatchStore> parse(String json) {
        var parsed = JsonParser.parseString(json);
        if (!parsed.isJsonObject()) throw new IllegalArgumentException("Ожидается объект JSON");
        var data = parsed.getAsJsonObject();
        return switch (text(data, "action", 32, false)) {
            case "create" -> {
                String name = name(data, "name");
                String arena = text(data, "arena", 32, true);
                yield match -> match.create(name, arena.isEmpty() ? null : map(match, arena));
            }
            case "arena" -> {
                String key = text(data, "key", 32, false);
                yield match -> match.select(map(match, key));
            }
            case "team-create" -> {
                String team = name(data, "name");
                yield match -> match.teamCreate(team);
            }
            case "team-add" -> {
                String team = name(data, "team");
                UUID id = player(data);
                yield match -> {
                    var online = match.server().getPlayerList().getPlayer(id);
                    if (online == null) throw new IllegalArgumentException("Игрок должен быть на сервере");
                    match.enroll(team, online);
                };
            }
            case "team-remove" -> {
                UUID id = player(data);
                yield match -> match.remove(id);
            }
            case "rules" -> {
                String timeout = text(data, "timeout", 5, false);
                if (!timeout.equals("score") && !timeout.equals("draw")) throw bad("timeout");
                var rules = new Rules(integer(data, "teamSize", 1, 12), integer(data, "preparation", 1, 180),
                        integer(data, "attack", 1, 180), integer(data, "slaThreshold", 5, 3600),
                        integer(data, "slaInterval", 5, 120), integer(data, "networkPoints", 0, 10000),
                        integer(data, "servicePoints", 0, 10000), integer(data, "flagPoints", 0, 10000),
                        integer(data, "outagePoints", 0, 10000), timeout);
                yield match -> match.webRules(rules);
            }
            case "equipment" -> {
                var item = ResourceLocation.tryParse(text(data, "item", 128, false));
                var allowed = data.get("allowed");
                if (item == null) throw bad("item");
                if (allowed == null || !allowed.isJsonPrimitive() || !allowed.getAsJsonPrimitive().isBoolean()) throw bad("allowed");
                yield match -> match.equipment(item, allowed.getAsBoolean());
            }
            case "forfeit" -> {
                String team = name(data, "team");
                yield match -> match.forfeit(team);
            }
            case "spawn" -> {
                String team = name(data, "team");
                BlockPos pos = position(data);
                yield match -> match.spawnAt(team, match.webArenaLevel(), pos, 0, 0);
            }
            case "station" -> {
                String role = text(data, "role", 12, false);
                BlockPos pos = position(data);
                if (role.equals("central")) yield match -> match.central(match.webArenaLevel(), pos);
                if (!List.of("access", "service", "submit").contains(role)) throw bad("role");
                String team = name(data, "team");
                yield match -> match.station(team, role, match.webArenaLevel(), pos);
            }
            case "central-ip" -> {
                String team = name(data, "team");
                String address = text(data, "address", 15, false);
                String mask = text(data, "mask", 15, false);
                String gateway = text(data, "gateway", 15, true);
                yield match -> match.centralIp(team, address, mask, gateway);
            }
            default -> throw bad("action");
        };
    }

    private static ArenaMaps.ArenaMap map(ArenaMatchStore match, String key) {
        return ArenaMaps.get(match.server()).get(key)
                .orElseThrow(() -> new IllegalArgumentException("Сохранённая арена не найдена"));
    }

    private static BlockPos position(JsonObject data) {
        return new BlockPos(integer(data, "x", -30000000, 30000000), integer(data, "y", -2048, 2047),
                integer(data, "z", -30000000, 30000000));
    }

    private static UUID player(JsonObject data) {
        String value = text(data, "player", 36, false);
        try {
            UUID id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) return id;
        } catch (IllegalArgumentException ignored) {
            // Report the same field error for every malformed UUID.
        }
        throw bad("player");
    }

    private static String name(JsonObject data, String key) {
        String value = text(data, key, 32, false);
        if (!value.matches("[\\p{L}\\p{N}_-]{1,32}")) throw bad(key);
        return value;
    }

    private static String text(JsonObject data, String key, int limit, boolean optional) {
        var value = data.get(key);
        if (value == null && optional) return "";
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw bad(key);
        String result = value.getAsString();
        if (result.length() > limit || !optional && result.isBlank()) throw bad(key);
        return result;
    }

    private static int integer(JsonObject data, String key, int min, int max) {
        var value = data.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw bad(key);
        String raw = value.getAsString();
        if (!raw.matches("-?[0-9]{1,9}")) throw bad(key);
        int result = Integer.parseInt(raw);
        if (result < min || result > max) throw bad(key);
        return result;
    }

    private static IllegalArgumentException bad(String key) {
        return new IllegalArgumentException("Некорректное поле " + key);
    }
}
