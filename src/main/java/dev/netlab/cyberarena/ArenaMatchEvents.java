package dev.netlab.cyberarena;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.event.entity.EntityTeleportEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.entity.item.ItemTossEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.Set;

public final class ArenaMatchEvents {
    private static final ThreadLocal<Boolean> MATCH_TELEPORT = ThreadLocal.withInitial(() -> false);
    private static final String ARENA_DROP = "netlabArenaDrop";

    private ArenaMatchEvents() {}

    public static void register(IEventBus events) {
        events.addListener(ArenaMatchEvents::tick);
        events.addListener(ArenaMatchEvents::playerTick);
        events.addListener(ArenaMatchEvents::teleport);
        events.addListener(EventPriority.LOWEST, ArenaMatchEvents::place);
        events.addListener(ArenaMatchEvents::breakBlock);
        events.addListener(EventPriority.HIGHEST, ArenaMatchEvents::interactBlock);
        events.addListener(EventPriority.HIGHEST, ArenaMatchEvents::interactItem);
        events.addListener(ArenaMatchEvents::attack);
        events.addListener(ArenaMatchEvents::damage);
        events.addListener(ArenaMatchEvents::explosion);
        events.addListener(ArenaMatchEvents::toss);
        events.addListener(ArenaMatchEvents::itemJoin);
        events.addListener(ArenaMatchEvents::itemPickup);
        events.addListener(ArenaMatchEvents::containerOpen);
    }

    private static void containerOpen(net.neoforged.neoforge.event.entity.player.PlayerContainerEvent.Open event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !ArenaMatchStore.get(player.server).participant(player)) return;
        var menu = event.getContainer();
        if (menu instanceof ArenaBagMenu || menu instanceof ArenaMultiCableMenu || menu instanceof ArenaServerMenu) return;
        if (player.containerMenu == menu) {
            player.closeContainer();
            player.displayClientMessage(net.minecraft.network.chat.Component.literal("Хранилища недоступны во время матча."), true);
        }
    }

    private static void toss(ItemTossEvent event) {
        if (event.getPlayer() instanceof ServerPlayer player && ArenaMatchStore.get(player.server).participant(player))
            event.setCanceled(true);
    }

    private static void itemJoin(net.neoforged.neoforge.event.entity.EntityJoinLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)
                || !(event.getEntity() instanceof net.minecraft.world.entity.item.ItemEntity item)) return;
        var match = ArenaMatchStore.get(level.getServer());
        var data = item.getPersistentData();
        if (data.contains(ARENA_DROP)) {
            if (!match.currentCompetitionItem(data.getString(ARENA_DROP))) event.setCanceled(true);
        } else if (!event.loadedFromDisk() && match.active() && match.protectedAt(level, item.blockPosition())) {
            data.putString(ARENA_DROP, match.matchId());
        }
    }

    private static void itemPickup(net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent.Pre event) {
        if (!(event.getPlayer() instanceof ServerPlayer player)) return;
        var match = ArenaMatchStore.get(player.server);
        var item = event.getItemEntity();
        boolean competitor = match.participant(player);
        if (item.getPersistentData().contains(ARENA_DROP)) {
            String id = item.getPersistentData().getString(ARENA_DROP);
            boolean current = match.currentCompetitionItem(id);
            if (!current) item.discard();
            if (!current || !competitor || !match.equipmentPermitted(item.getItem().getItem())
                    || !match.equipmentAllowed(player, player.serverLevel(), item.blockPosition()))
                event.setCanPickup(net.neoforged.neoforge.common.util.TriState.FALSE);
        } else if (competitor) {
            event.setCanPickup(net.neoforged.neoforge.common.util.TriState.FALSE);
        }
    }

    static boolean movePlayer(ServerPlayer player, ServerLevel level, double x, double y, double z, float yaw, float pitch) {
        MATCH_TELEPORT.set(true);
        try {
            return player.teleportTo(level, x, y, z, Set.of(), yaw, pitch);
        } finally {
            MATCH_TELEPORT.remove();
        }
    }

    private static void tick(ServerTickEvent.Post event) {
        ArenaMatchStore.get(event.getServer()).tick();
    }

    private static void playerTick(PlayerTickEvent.Post event) {
        if (event.getEntity() instanceof ServerPlayer player) ArenaMatchStore.get(player.server).playerTick(player);
    }

    private static void teleport(EntityTeleportEvent event) {
        if (MATCH_TELEPORT.get()) return;
        if (event.getEntity() instanceof ServerPlayer player && ArenaMatchStore.get(player.server).participant(player))
            event.setCanceled(true);
    }

    private static boolean blocked(ServerLevel level, BlockPos pos, ServerPlayer player) {
        var match = ArenaMatchStore.get(level.getServer());
        return match.protectedAt(level, pos) || (player != null && match.participant(player));
    }

    private static void place(BlockEvent.EntityPlaceEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        var match = ArenaMatchStore.get(level.getServer());
        var player = event.getEntity() instanceof ServerPlayer serverPlayer ? serverPlayer : null;
        if (!blocked(level, event.getPos(), player)) return;
        if (player == null || !match.canBuild(player, level, event.getPos())
                || !(event.getPlacedBlock().getBlock() instanceof dev.netlab.DeviceBlock)
                || !match.equipmentPermitted(event.getPlacedBlock().getBlock().asItem())
                || event.getPlacedBlock().is(dev.netlab.NetLab.CTF_CENTRAL_SERVER.get())) {
            event.setCanceled(true);
            return;
        }
        match.rememberPlacement(player, event.getPos());
        ArenaInventory.keepBasicEquipment(match, player, event.getPlacedBlock().getBlock().asItem(), event.getPos().immutable());
    }

    private static void breakBlock(BlockEvent.BreakEvent event) {
        if (event.getLevel() instanceof ServerLevel level && event.getPlayer() instanceof ServerPlayer player
                && (blocked(level, event.getPos(), player) || ArenaMatchStore.get(player.server).fixedStation(level, event.getPos()))
                && !ArenaMatchStore.get(player.server).mayBreak(player, level, event.getPos())) event.setCanceled(true);
    }

    private static void interactBlock(PlayerInteractEvent.RightClickBlock event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        var level = player.serverLevel();
        var match = ArenaMatchStore.get(player.server);
        if (match.canOpenSubmit(player, event.getPos())) return;
        if (match.participant(player) && !match.equipmentPermitted(event.getItemStack().getItem())) {
            event.setCanceled(true);
            return;
        }
        if ((blocked(level, event.getPos(), player) || match.fixedStation(level, event.getPos()) && match.centralAt(level, event.getPos()))
                && !match.equipmentAllowed(player, level, event.getPos())) {
            event.setCanceled(true);
            return;
        }
        if (event.getHand() != net.minecraft.world.InteractionHand.MAIN_HAND
                || !event.getItemStack().is(dev.netlab.NetLab.CTF_FLASH.get()) || !match.participant(player)) return;
        if (match.accessAt(player, event.getPos())) {
            try {
                ArenaGameService.request(player, event.getPos(), event.getItemStack());
            } catch (IllegalArgumentException error) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(error.getMessage()));
            }
            event.setCancellationResult(net.minecraft.world.InteractionResult.SUCCESS);
            event.setCanceled(true);
        }
    }

    private static void interactItem(PlayerInteractEvent.RightClickItem event) {
        if (event.getEntity() instanceof ServerPlayer player && ArenaMatchStore.get(player.server).participant(player)
                && !(event.getItemStack().getItem() instanceof ArenaMultiCableItem)
                && !(event.getItemStack().getItem() instanceof ArenaBagItem))
            event.setCanceled(true);
    }

    private static void attack(AttackEntityEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && blocked(player.serverLevel(), event.getTarget().blockPosition(), player))
            event.setCanceled(true);
    }

    private static void damage(LivingIncomingDamageEvent event) {
        if (!(event.getEntity().level() instanceof ServerLevel level)) return;
        var match = ArenaMatchStore.get(level.getServer());
        if (event.getEntity() instanceof ServerPlayer target && (match.participant(target)
                || match.protectedAt(level, target.blockPosition()))
                || event.getSource().getEntity() instanceof ServerPlayer attacker && match.participant(attacker))
            event.setCanceled(true);
    }

    private static void explosion(ExplosionEvent.Detonate event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        var match = ArenaMatchStore.get(level.getServer());
        if (!match.active() && !match.terrainBusy()) return;
        event.getAffectedBlocks().removeIf(pos -> match.protectedAt(level, pos) || match.fixedStation(level, pos));
        event.getAffectedEntities().removeIf(entity -> match.protectedAt(level, entity.blockPosition())
                || entity instanceof ServerPlayer player && match.participant(player));
    }

    public static boolean equipmentAllowed(ServerPlayer player, BlockPos origin) {
        return equipmentAllowed(player, player.serverLevel(), origin);
    }

    public static boolean equipmentAllowed(ServerPlayer player, ServerLevel level, BlockPos origin) {
        return ArenaMatchStore.get(player.server).equipmentAllowed(player, level, origin);
    }

    public static boolean externalGatewayAllowed(ServerLevel level, BlockPos pos) {
        return !ArenaMatchStore.get(level.getServer()).protectedAt(level, pos);
    }

    public static boolean competitionCable(ServerPlayer player, dev.netlab.RoutedCableItem cable) {
        return cable instanceof ArenaMultiCableItem && ArenaMatchStore.get(player.server).participant(player);
    }

    public static boolean cableModeAllowed(ServerPlayer player, String mode) {
        return ArenaMatchStore.get(player.server).cableModePermitted(mode);
    }

    public static boolean mayDisconnect(ServerPlayer player, dev.netlab.DeviceEntity device, int port, boolean power) {
        return ArenaMatchStore.get(player.server).mayDisconnect(player, device, port, power);
    }

    /** Split the final topology after physical, wireless and addon links have been assembled. */
    public static void isolate(ServerLevel level, dev.netlab.core.Network network,
                               java.util.function.LongFunction<BlockPos> physicalPosition) {
        var match = ArenaMatchStore.get(level.getServer());
        if (!match.active() && !match.terrainBusy()) return;
        var partitions = new java.util.HashMap<Long, ArenaRegion.Side>();
        java.util.function.LongFunction<ArenaRegion.Side> partition = id -> partitions.computeIfAbsent(id, key -> {
            var host = dev.netlab.api.PortableHosts.find(level, key);
            var position = host == null ? physicalPosition.apply(key) : BlockPos.containing(host.location());
            return match.partition(level, position);
        });
        network.wires.removeIf(wire -> {
            var from = partition.apply(wire.a().device());
            var to = partition.apply(wire.b().device());
            var a = physicalPosition.apply(wire.a().device());
            var b = physicalPosition.apply(wire.b().device());
            if (match.centralAt(level, a) || match.centralAt(level, b)) {
                if (match.terrainBusy()) return true;
                return match.centralAt(level, a)
                        ? !match.centralBackhaul(level, wire.a(), wire.b())
                        : !match.centralBackhaul(level, wire.b(), wire.a());
            }
            if (match.terrainBusy()) return from != ArenaRegion.Side.OUTSIDE || to != ArenaRegion.Side.OUTSIDE;
            return match.wallActive() && from != to || from == ArenaRegion.Side.OUTSIDE ^ to == ArenaRegion.Side.OUTSIDE;
        });
    }
}
