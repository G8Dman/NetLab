package dev.netlab;

import dev.netlab.api.RackDevices;
import dev.netlab.core.RackLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;

/** Views the bays of both halves without moving either block entity or its stored equipment. */
public final class RackPanel {
    public static final int PANEL_BAY = -1;
    public record Bay(String name, boolean installed, boolean accessible) {}
    public record State(List<Bay> bays, List<String> power) {}

    public static void send(ServerPlayer player, BlockPos pos, boolean open) {
        var level = player.serverLevel();
        if (player.distanceToSqr(pos.getCenter()) > 64 || !level.hasChunkAt(pos)) return;
        var state = level.getBlockState(pos);
        var mate = RackBlock.partner(level, pos, state);
        if (mate == null || !(level.getBlockEntity(pos) instanceof DeviceEntity local)
                || !(level.getBlockEntity(mate) instanceof DeviceEntity other)) {
            if (!open) send(player, pos, new State(List.of(), List.of()), false);
            return;
        }
        boolean isBottom = state.getValue(DeviceBlock.RACK_PART) == RackBlock.LOWER;
        var bottom = isBottom ? local : other;
        var top = isBottom ? other : local;
        var bays = new ArrayList<Bay>(2 * RackLayout.BAY_COUNT);
        collect(player, bottom, bays);
        collect(player, top, bays);
        send(player, bottom.getBlockPos(), new State(bays, List.of(supply(bottom), supply(top))), open);
    }

    private static void collect(ServerPlayer player, DeviceEntity host, List<Bay> bays) {
        boolean reachable = player.distanceToSqr(host.getBlockPos().getCenter()) <= 64;
        for (int slot : RackLayout.BOTTOM_TO_TOP) {
            var device = host.bayDevice(slot);
            boolean occupied = device != null && !device.kind.equals("rack");
            boolean accessible = occupied && reachable && RackDevices.allowed(player, host, slot);
            bays.add(new Bay(accessible ? DeviceEntity.cleanName(device.hostname) : "", occupied, accessible));
        }
    }

    private static String supply(DeviceEntity host) {
        if (!host.rackSupply) return "отсек свободен";
        return host.rackPowered ? "включён" : "ожидает питание";
    }

    private static void send(ServerPlayer player, BlockPos bottom, State state, boolean open) {
        PacketDistributor.sendToPlayer(player, new Packets.PanelData(bottom, PANEL_BAY, FrontPanel.GSON.toJson(state), open));
    }

    private RackPanel() {}
}
