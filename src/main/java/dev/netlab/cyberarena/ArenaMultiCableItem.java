package dev.netlab.cyberarena;

import dev.netlab.CableGeometry;
import dev.netlab.DeviceEntity;
import dev.netlab.NetLab;
import dev.netlab.RoutedCableItem;
import dev.netlab.core.CableKind;
import dev.netlab.core.WallCablePath;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;

import java.util.List;

public final class ArenaMultiCableItem extends RoutedCableItem {
    public ArenaMultiCableItem(Properties properties) { super(properties); }

    static List<String> types() {
        var types = new java.util.LinkedHashSet<>(CableKind.TYPES);
        ArenaBagItem.catalog().stream().filter(dev.netlab.CableItem.class::isInstance)
                .map(item -> ((dev.netlab.CableItem) item).cableType).sorted().forEach(types::add);
        types.add("power");
        return List.copyOf(types);
    }

    public static String type(ItemStack stack) {
        String selected = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getString("netlabCableType");
        return CableKind.TYPES.contains(selected) || selected.equals("power") || CableKind.EXTRA_MEDIA.containsKey(selected) ? selected : "copper";
    }

    @Override public Component getName(ItemStack stack) { return Component.literal("Мультикабель · " + type(stack)); }

    @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        var stack = player.getItemInHand(hand);
        if (!(player instanceof ServerPlayer serverPlayer)) return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
        var match = ArenaMatchStore.get(serverPlayer.server);
        if (!match.participant(serverPlayer) || (match.state() != MatchClock.State.PREPARATION && match.state() != MatchClock.State.ATTACK)) {
            serverPlayer.displayClientMessage(Component.literal("Выбор кабеля доступен участникам активного матча."), true);
            return InteractionResultHolder.fail(stack);
        }
        var allowed = types().stream().filter(match::cableModePermitted).toList();
        if (allowed.isEmpty()) {
            serverPlayer.displayClientMessage(Component.literal("Правила матча отключили все режимы мультикабеля."), true);
            return InteractionResultHolder.fail(stack);
        }
        clear(player.getUUID());
        NetLab.POWER_CABLE.get().clear(player.getUUID());
        if (player.isShiftKeyDown()) {
            serverPlayer.openMenu(new SimpleMenuProvider(
                    (id, inventory, ignored) -> new ArenaMultiCableMenu(id, inventory, hand.ordinal(), allowed),
                    Component.literal("Тип мультикабеля")), buffer -> {
                        buffer.writeVarInt(hand.ordinal());
                        buffer.writeVarInt(allowed.size());
                        allowed.forEach(buffer::writeUtf);
                    });
        } else {
            int next = (allowed.indexOf(type(stack)) + 1) % allowed.size();
            selectMode(stack, allowed.get(next));
            player.displayClientMessage(Component.literal("Мультикабель: " + allowed.get(next)), true);
        }
        return InteractionResultHolder.success(stack);
    }

    static void selectMode(ItemStack stack, String mode) {
        var data = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        data.putString("netlabCableType", mode);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
    }

    @Override public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
        String selected = type(stack);
        lines.add(Component.literal("Тип: " + selected + " · " + typeDescription(selected)));
        lines.add(Component.literal("ПКМ: следующий тип; Shift+ПКМ в воздух: меню"));
        lines.add(Component.literal("Совместимость: только подходящие разъёмы; максимум " + NetLab.MAX_LENGTH.get() + " блоков и 32 крепления."));
        lines.add(Component.literal(selected.equals("power") ? "Подача FE зависит от блока питания."
                : "Скорость зависит от портов и параметров линии."));
        lines.add(Component.literal("Мультикабель не расходуется в матче."));
    }

    public static String typeDescription(String type) {
        return switch (type) {
            case "copper" -> "медный Ethernet";
            case "crossover" -> "кроссовый Ethernet";
            case "console" -> "консольный";
            case "serial_dce" -> "Serial DCE";
            case "serial_dte" -> "Serial DTE";
            case "fiber" -> "оптоволокно";
            case "phone" -> "телефонный";
            case "async" -> "async/console";
            case "power" -> "питание";
            default -> CableKind.EXTRA_NAMES.getOrDefault(type, type);
        };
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
