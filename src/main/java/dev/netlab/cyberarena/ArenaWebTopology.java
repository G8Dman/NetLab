package dev.netlab.cyberarena;

import dev.netlab.WirelessWorld;
import dev.netlab.core.Device;
import dev.netlab.core.Network;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Judge-only, sanitized view of the currently loaded NetLab arena topology. */
final class ArenaWebTopology {
    private ArenaWebTopology() {}

    static Map<String, Object> snapshot(ArenaMatchStore match) {
        var arena = match.arena();
        var empty = Map.<String, Object>of("devices", List.of(), "links", List.of(), "players", List.of(), "stations", List.of());
        if (arena == null) return empty;
        var dimension = ResourceKey.create(Registries.DIMENSION, arena.dimension());
        ServerLevel level = match.server().getLevel(dimension);
        if (level == null) return empty;

        Network network = WirelessWorld.topologySnapshot(level);
        Map<Long, BlockPos> positions = new HashMap<>();
        for (long id : network.devices.keySet()) {
            var position = WirelessWorld.devicePosition(level, id);
            if (contains(arena, position) || match.centralAt(level, position)) positions.put(id, position);
        }

        var devices = new ArrayList<Map<String, Object>>();
        for (var entry : network.devices.entrySet()) {
            long id = entry.getKey();
            var pos = positions.get(id);
            if (pos == null) continue;
            Device device = entry.getValue();
            var interfaces = new ArrayList<Map<String, Object>>();
            for (int i = 0; i < device.ports.size(); i++) {
                Device.Port port = device.ports.get(i);
                if (port.hidden || port.console) continue;
                var iface = new LinkedHashMap<String, Object>();
                iface.put("index", i);
                iface.put("name", safeText(device.portName(i), 48));
                iface.put("up", network.interfaceUp(id, i));
                iface.put("virtual", port.virtual);
                iface.put("vlan", port.vlan);
                if (!port.ip.isBlank()) iface.put("ip", safeText(port.ip, 64));
                if (!port.mask.isBlank()) iface.put("mask", safeText(port.mask, 64));
                interfaces.add(iface);
            }
            var item = new LinkedHashMap<String, Object>();
            item.put("id", Long.toString(id));
            item.put("kind", safeText(device.kind, 32));
            item.put("hostname", safeText(device.hostname, 64));
            item.put("x", pos.getX()); item.put("y", pos.getY()); item.put("z", pos.getZ());
            item.put("interfaces", interfaces);
            devices.add(item);
        }

        var links = new ArrayList<Map<String, Object>>();
        for (Network.Wire wire : network.wires) {
            if (!positions.containsKey(wire.a().device()) || !positions.containsKey(wire.b().device())) continue;
            var link = new LinkedHashMap<String, Object>();
            link.put("a", endpoint(wire.a()));
            link.put("b", endpoint(wire.b()));
            link.put("type", safeText(wire.type(), 32));
            link.put("length", wire.length());
            link.put("up", network.linkUp(wire.a().device(), wire.a().port())
                    && network.linkUp(wire.b().device(), wire.b().port()));
            links.add(link);
        }

        var participants = new ArrayList<Map<String, Object>>();
        for (ServerPlayer player : match.server().getPlayerList().getPlayers()) {
            if (player.serverLevel() != level || !match.participant(player) || !contains(arena, player.blockPosition())) continue;
            var item = new LinkedHashMap<String, Object>();
            item.put("name", safeText(player.getGameProfile().getName(), 64));
            item.put("team", safeText(match.teamName(player.getUUID()), 64));
            item.put("x", player.getX()); item.put("y", player.getY()); item.put("z", player.getZ());
            item.put("yaw", player.getYRot());
            participants.add(item);
        }

        var stations = new ArrayList<Map<String, Object>>();
        for (ArenaMatchStore.Station station : match.stationsForWeb()) {
            if (!station.dimension().equals(level.dimension().location().toString())) continue;
            BlockPos pos = BlockPos.of(station.position());
            var item = new LinkedHashMap<String, Object>();
            item.put("team", safeText(station.team(), 64));
            item.put("role", safeText(station.role(), 32));
            item.put("x", pos.getX()); item.put("y", pos.getY()); item.put("z", pos.getZ());
            stations.add(item);
        }

        var result = new LinkedHashMap<String, Object>();
        result.put("dimension", level.dimension().location().toString());
        result.put("devices", devices);
        result.put("links", links);
        result.put("players", participants);
        result.put("stations", stations);
        return result;
    }

    private static Map<String, Object> endpoint(Network.Endpoint endpoint) {
        return Map.of("device", Long.toString(endpoint.device()), "port", endpoint.port());
    }

    private static String safeText(String value, int maxLength) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\p{Cntrl}§]", "").strip();
        return clean.substring(0, Math.min(maxLength, clean.length()));
    }

    private static boolean contains(ArenaMaps.ArenaMap arena, BlockPos pos) {
        return arena.region().contains(pos.getX(), pos.getZ())
                && pos.getY() >= arena.cornerA().getY() && pos.getY() <= arena.cornerB().getY();
    }
}
