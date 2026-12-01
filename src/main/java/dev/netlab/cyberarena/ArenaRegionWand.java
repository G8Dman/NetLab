package dev.netlab.cyberarena;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Admin-only region selector: left click sets corner A, right click sets corner B. */
public final class ArenaRegionWand extends Item {
    static final class Selection {
        BlockPos a;
        BlockPos b;
        net.minecraft.resources.ResourceLocation dimension;
        ArenaRegion.Axis axis = ArenaRegion.Axis.AUTO;
    }

    private static final Map<UUID, Selection> SELECTIONS = new ConcurrentHashMap<>();

    public ArenaRegionWand(Properties properties) { super(properties.stacksTo(1)); }

    @Override public InteractionResult useOn(UseOnContext context) {
        if (context.getLevel().isClientSide) return InteractionResult.sidedSuccess(true);
        if (!(context.getPlayer() instanceof ServerPlayer player)) return InteractionResult.PASS;
        if (!player.hasPermissions(2)) {
            player.displayClientMessage(Component.literal("Region Wand доступен только администраторам."), true);
            return InteractionResult.FAIL;
        }
        Selection selection = SELECTIONS.computeIfAbsent(player.getUUID(), id -> new Selection());
        if (player.isShiftKeyDown()) {
            ArenaMapCommands.sendAxisMenu(player, selection.axis);
        } else {
            if (selection.dimension != null && !selection.dimension.equals(context.getLevel().dimension().location())) {
                player.displayClientMessage(Component.literal("Оба угла должны быть в одном измерении."), true);
                return InteractionResult.FAIL;
            }
            selection.b = context.getClickedPos().immutable();
            if (selection.dimension == null) selection.dimension = context.getLevel().dimension().location();
            player.displayClientMessage(Component.literal("Угол B: " + position(selection.b) + " (" + selection.dimension + ")."), true);
        }
        return InteractionResult.SUCCESS;
    }

    @Override public net.minecraft.world.InteractionResultHolder<net.minecraft.world.item.ItemStack> use(
            net.minecraft.world.level.Level level, net.minecraft.world.entity.player.Player player,
            net.minecraft.world.InteractionHand hand) {
        var item = player.getItemInHand(hand);
        if (!player.isShiftKeyDown()) return net.minecraft.world.InteractionResultHolder.pass(item);
        if (player instanceof ServerPlayer server && server.hasPermissions(2)) {
            var selection = SELECTIONS.computeIfAbsent(server.getUUID(), id -> new Selection());
            ArenaMapCommands.sendAxisMenu(server, selection.axis);
        }
        return net.minecraft.world.InteractionResultHolder.sidedSuccess(item, level.isClientSide);
    }

    public static void leftClick(PlayerInteractEvent.LeftClickBlock event) {
        if (!(event.getEntity() instanceof ServerPlayer player)
                || !(player.getMainHandItem().getItem() instanceof ArenaRegionWand
                || player.getOffhandItem().getItem() instanceof ArenaRegionWand)) return;
        event.setCanceled(true);
        if (!player.hasPermissions(2)) {
            player.displayClientMessage(Component.literal("Region Wand доступен только администраторам."), true);
            return;
        }
        Selection selection = SELECTIONS.computeIfAbsent(player.getUUID(), id -> new Selection());
        if (selection.dimension != null && !selection.dimension.equals(player.level().dimension().location())) {
            player.displayClientMessage(Component.literal("Оба угла должны быть в одном измерении."), true);
            return;
        }
        selection.a = event.getPos().immutable();
        selection.b = null;
        selection.dimension = player.level().dimension().location();
        player.displayClientMessage(Component.literal("Угол A: " + position(selection.a) + " (" + selection.dimension + "). ПКМ — угол B."), true);
    }

    static Selection selection(ServerPlayer player) { return SELECTIONS.get(player.getUUID()); }
    static void setAxis(ServerPlayer player, ArenaRegion.Axis axis) {
        SELECTIONS.computeIfAbsent(player.getUUID(), id -> new Selection()).axis = axis;
    }
    static void setSelection(ServerPlayer player, BlockPos a, BlockPos b,
                             net.minecraft.resources.ResourceLocation dimension, ArenaRegion.Axis axis) {
        Selection selection = new Selection();
        selection.a = a.immutable(); selection.b = b.immutable(); selection.dimension = dimension; selection.axis = axis;
        SELECTIONS.put(player.getUUID(), selection);
    }
    static void clear(ServerPlayer player) { SELECTIONS.remove(player.getUUID()); }
    static String position(BlockPos pos) { return pos.getX() + ", " + pos.getY() + ", " + pos.getZ(); }
}
