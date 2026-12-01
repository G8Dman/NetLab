package dev.netlab.cyberarena;

import dev.netlab.CableGeometry;
import dev.netlab.CableInventory;
import dev.netlab.DeviceEntity;
import dev.netlab.NetLab;
import dev.netlab.RoutedCableItem;
import dev.netlab.core.CableKind;
import dev.netlab.core.WallCablePath;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;

import java.util.List;

public final class ArenaMultiCableItem extends RoutedCableItem {
    public ArenaMultiCableItem(Properties properties) { super(properties); }

    public static String type(ItemStack stack) {
        String selected = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getString("netlabCableType");
        return CableKind.TYPES.contains(selected) ? selected : "copper";
    }

    @Override public Component getName(ItemStack stack) { return Component.literal("Мультикабель · " + type(stack)); }

    @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        var stack = player.getItemInHand(hand);
        if (!level.isClientSide && !player.isShiftKeyDown()) {
            var types = CableKind.TYPES;
            int next = (types.indexOf(type(stack)) + 1) % types.size();
            var data = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
            data.putString("netlabCableType", types.get(next));
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
            clear(player.getUUID());
            player.displayClientMessage(Component.literal("Мультикабель: " + types.get(next)), true);
            return InteractionResultHolder.success(stack);
        }
        return super.use(level, player, hand);
    }

    @Override protected int pick(DeviceEntity host, BlockHitResult hit, Player player) {
        return CableGeometry.clickedPort(host, hit, player);
    }
    @Override protected String identity(DeviceEntity host, int port) {
        var device = host.portDevice(port);
        int index = port % 128;
        return device == null || index < 0 || index >= device.ports.size() || device.ports.get(index).hidden || device.ports.get(index).virtual
                ? "" : device.identity + ":" + device.portName(index) + ":" + host.portEpoch(port);
    }
    @Override protected boolean occupied(DeviceEntity host, int port) { return host.links.containsKey(port); }
    @Override protected void disconnect(DeviceEntity host, int port, Player player) { host.disconnect(port, player); }
    @Override protected List<WallCablePath.Point> path(DeviceEntity a, int ap, DeviceEntity b, int bp, List<WallCablePath.Point> anchors) {
        return CableGeometry.route(a, ap, b, bp, anchors);
    }
    @Override protected Connection connect(DeviceEntity a, int ap, DeviceEntity b, int bp, List<WallCablePath.Point> anchors) {
        return new Connection(false, "Передай мультикабель в активную руку");
    }
    @Override protected Connection connect(DeviceEntity a, int ap, DeviceEntity b, int bp, List<WallCablePath.Point> anchors,
                                           boolean assisted, ItemStack stack) {
        String cable = type(stack);
        if (a == b && ap / 128 == bp / 128) return new Connection(false, "Выбери другое устройство или другую ячейку шкафа.");
        var from = a.portDevice(ap);
        var to = b.portDevice(bp);
        if (from == null || to == null || !CableKind.compatible(cable, from, ap % 128, to, bp % 128))
            return new Connection(false, "Этот кабель несовместим с выбранными разъёмами: " + cable);
        if (a.links.containsKey(ap) || b.links.containsKey(bp)) return new Connection(false, "Разъём занят.");
        if (!WallCablePath.valid(path(a, ap, b, bp, anchors), NetLab.MAX_LENGTH.get()))
            return new Connection(false, "Маршрут кабеля превышает максимальную длину.");
        String stored = CableKind.storedType(cable, a.getBlockPos().asLong(), ap, b.getBlockPos().asLong(), bp);
        a.connectionChanged(ap);
        b.connectionChanged(bp);
        a.links.put(ap, new DeviceEntity.Peer(b.getBlockPos().asLong(), bp, color(), "", stored, anchors));
        b.links.put(bp, new DeviceEntity.Peer(a.getBlockPos().asLong(), ap, color(), "", stored, anchors.reversed()));
        a.changed();
        b.changed();
        return new Connection(true, "Подключён мультикабель: " + cable);
    }
    @Override protected String portHint() { return "ПКМ по воздуху — тип кабеля. Выбери первый разъём."; }
    @Override protected int color() { return CableKind.color("copper"); }
}
