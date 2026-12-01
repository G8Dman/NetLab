package dev.netlab.cyberarena;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import dev.netlab.NetLab;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/** Administrator commands for authoring and inspecting virtual CTF arena maps. */
public final class ArenaMapCommands {
    private static final Map<UUID, String> SELECTED_MAPS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> PREVIEW_AT = new ConcurrentHashMap<>();
    private static final int MAX_EDGE_SAMPLES = 32;
    private static final long PREVIEW_COOLDOWN_TICKS = 20;

    private ArenaMapCommands() {}

    /** Current catalog value selected or last saved/loaded by this player, or null if stale/absent. */
    public static ArenaMaps.ArenaMap selectedMap(ServerPlayer player) {
        String key = SELECTED_MAPS.get(player.getUUID());
        if (key == null) return null;
        return ArenaMaps.get(player.server).get(key).orElse(null);
    }

    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        SELECTED_MAPS.remove(event.getEntity().getUUID());
        PREVIEW_AT.remove(event.getEntity().getUUID());
        if (event.getEntity() instanceof ServerPlayer player) ArenaRegionWand.clear(player);
    }

    public static void register(RegisterCommandsEvent event) {
        var mapCommands = literal("map").requires(source -> source.hasPermission(2))
                .executes(context -> help((ServerPlayer) context.getSource().getPlayerOrException()))
                .then(literal("list").executes(context -> list((ServerPlayer) context.getSource().getPlayerOrException())))
                .then(axisCommands())
                .then(literal("save").then(argument("key", StringArgumentType.word()).executes(context ->
                        save((ServerPlayer) context.getSource().getPlayerOrException(), StringArgumentType.getString(context, "key")))))
                .then(literal("load").then(argument("key", StringArgumentType.word()).executes(context ->
                        load((ServerPlayer) context.getSource().getPlayerOrException(), StringArgumentType.getString(context, "key")))))
                .then(literal("delete").then(argument("key", StringArgumentType.word()).executes(context ->
                        delete((ServerPlayer) context.getSource().getPlayerOrException(), StringArgumentType.getString(context, "key")))))
                .then(literal("info").executes(context -> infoCurrent((ServerPlayer) context.getSource().getPlayerOrException()))
                        .then(argument("key", StringArgumentType.word()).executes(context ->
                                info((ServerPlayer) context.getSource().getPlayerOrException(), StringArgumentType.getString(context, "key")))))
                .then(literal("preview").executes(context -> previewSelection((ServerPlayer) context.getSource().getPlayerOrException()))
                        .then(argument("key", StringArgumentType.word()).executes(context ->
                                preview((ServerPlayer) context.getSource().getPlayerOrException(), StringArgumentType.getString(context, "key")))))
                .then(literal("cancel").executes(context -> cancel((ServerPlayer) context.getSource().getPlayerOrException())));
        event.getDispatcher().register(literal("netlab").then(literal("ctf").requires(source -> source.hasPermission(2)).then(mapCommands)));
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<net.minecraft.commands.CommandSourceStack> axisCommands() {
        var command = literal("axis");
        for (var axis : ArenaRegion.Axis.values()) {
            command.then(literal(axis.name().toLowerCase(java.util.Locale.ROOT)).executes(context -> {
                var player = context.getSource().getPlayerOrException();
                ArenaRegionWand.setAxis(player, axis);
                player.sendSystemMessage(Component.literal("Ось разделения: " + axis));
                return 1;
            }));
        }
        return command;
    }

    static void sendAxisMenu(ServerPlayer player, ArenaRegion.Axis current) {
        var menu = Component.literal("Ось разделения " + current + "  ");
        for (var axis : ArenaRegion.Axis.values()) {
            String command = "/netlab ctf map axis " + axis.name().toLowerCase(java.util.Locale.ROOT);
            menu.append(Component.literal("[" + axis + "] ").withStyle(style -> style
                    .withColor(net.minecraft.ChatFormatting.AQUA)
                    .withClickEvent(new net.minecraft.network.chat.ClickEvent(
                            net.minecraft.network.chat.ClickEvent.Action.RUN_COMMAND, command))));
        }
        player.sendSystemMessage(menu);
    }

    private static int help(ServerPlayer player) {
        String help = "/netlab ctf map: Region Wand (ЛКМ A, ПКМ B), save <key>, load <key>, list, info [key], delete <key>, preview [key], cancel.";
        if (player.getInventory().contains(new ItemStack(NetLab.CTF_REGION_WAND.get()))) {
            player.sendSystemMessage(Component.literal(help + " Region Wand уже есть в инвентаре."));
        } else {
            ItemStack wand = new ItemStack(NetLab.CTF_REGION_WAND.get());
            if (player.getInventory().add(wand)) player.sendSystemMessage(Component.literal(help + " Region Wand выдан."));
            else player.sendSystemMessage(Component.literal(help + " Инвентарь занят: освободи слот и выполни /netlab ctf map ещё раз."));
        }
        return 1;
    }

    private static int list(ServerPlayer player) {
        var maps = ArenaMaps.get(player.server).all();
        if (maps.isEmpty()) player.sendSystemMessage(Component.literal("Каталог арен пуст. Region Wand: ЛКМ угол A, ПКМ угол B; затем /netlab ctf map save <key>."));
        else {
            player.sendSystemMessage(Component.literal("CTF карты (" + maps.size() + "):"));
            for (var map : maps) player.sendSystemMessage(Component.literal("• " + map.key() + " — " + map.dimension() + ", " + dimensions(map)));
        }
        return maps.size();
    }

    private static int save(ServerPlayer player, String key) {
        try {
            ArenaRegionWand.Selection selection = ArenaRegionWand.selection(player);
            if (selection == null || selection.a == null || selection.b == null || selection.dimension == null)
                throw new IllegalArgumentException("Сначала отметь два угла Region Wand: ЛКМ A и ПКМ B.");
            if (!selection.dimension.equals(player.level().dimension().location()))
                throw new IllegalArgumentException("Перейди в измерение выбранных углов перед сохранением.");
            ArenaMaps.ArenaMap map = ArenaMaps.ArenaMap.of(key, selection.dimension, selection.a, selection.b, selection.axis);
            ArenaMaps.get(player.server).put(map);
            SELECTED_MAPS.put(player.getUUID(), map.key());
            player.sendSystemMessage(Component.literal("Карта " + map.key() + " сохранена: " + map.dimension() + ", " + dimensions(map)
                    + ", split " + map.region().axis() + ". Матч использует собственный снимок карты."));
            return 1;
        } catch (IllegalArgumentException | ArithmeticException exception) {
            player.sendSystemMessage(Component.literal("Не сохранено: " + exception.getMessage()));
            return 0;
        }
    }

    private static int load(ServerPlayer player, String key) {
        try {
            ArenaMaps.ArenaMap map = ArenaMaps.get(player.server).get(key).orElse(null);
            if (map == null) throw new IllegalArgumentException("Карта не найдена: " + key);
            ArenaRegionWand.setSelection(player, map.cornerA(), map.cornerB(), map.dimension(), map.region().axis());
            SELECTED_MAPS.put(player.getUUID(), map.key());
            player.sendSystemMessage(Component.literal("Карта " + map.key() + " загружена в выбор Region Wand. " + map.dimension()
                    + ", " + dimensions(map) + ". Мир не изменён."));
            return 1;
        } catch (IllegalArgumentException exception) {
            player.sendSystemMessage(Component.literal("Не загружено: " + exception.getMessage()));
            return 0;
        }
    }

    private static int delete(ServerPlayer player, String key) {
        try {
            if (!ArenaMaps.get(player.server).remove(key)) throw new IllegalArgumentException("Карта не найдена: " + key);
            SELECTED_MAPS.remove(player.getUUID(), key);
            player.sendSystemMessage(Component.literal("Карта " + key + " удалена из каталога. Снимки активных матчей не меняются."));
            return 1;
        } catch (IllegalArgumentException exception) {
            player.sendSystemMessage(Component.literal("Не удалено: " + exception.getMessage()));
            return 0;
        }
    }

    private static int info(ServerPlayer player, String key) {
        try {
            ArenaMaps.ArenaMap map = ArenaMaps.get(player.server).get(key).orElse(null);
            if (map == null) throw new IllegalArgumentException("Карта не найдена: " + key);
            player.sendSystemMessage(Component.literal(map.key() + " — " + map.dimension() + "; A " + ArenaRegionWand.position(map.cornerA())
                    + "; B " + ArenaRegionWand.position(map.cornerB()) + "; размеры " + dimensions(map) + "; ось " + map.region().axis()
                    + "; split A/B по " + map.region().axis() + "; объём " + map.volume() + " блоков."));
            return 1;
        } catch (IllegalArgumentException | ArithmeticException exception) {
            player.sendSystemMessage(Component.literal("Информация недоступна: " + exception.getMessage()));
            return 0;
        }
    }

    private static int infoCurrent(ServerPlayer player) {
        try {
            ArenaRegionWand.Selection selection = ArenaRegionWand.selection(player);
            if (selection != null && selection.a != null && selection.b != null && selection.dimension != null) {
                ArenaMaps.ArenaMap map = ArenaMaps.ArenaMap.of("selection", selection.dimension,
                        selection.a, selection.b, selection.axis);
                player.sendSystemMessage(Component.literal("Текущий выбор — " + map.dimension() + "; A " + ArenaRegionWand.position(map.cornerA())
                        + "; B " + ArenaRegionWand.position(map.cornerB()) + "; размеры " + dimensions(map) + "; ось " + map.region().axis()
                        + "; объём " + map.volume() + " блоков."));
                return 1;
            }
            ArenaMaps.ArenaMap selected = selectedMap(player);
            if (selected != null) return info(player, selected.key());
            throw new IllegalArgumentException("Сначала отметь регион или загрузи карту.");
        } catch (IllegalArgumentException | ArithmeticException exception) {
            player.sendSystemMessage(Component.literal("Информация недоступна: " + exception.getMessage()));
            return 0;
        }
    }

    /** Show the current outline periodically while an administrator holds the Region Wand. */
    public static void playerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || player.tickCount % 20 != 0
                || !player.hasPermissions(2)
                || !(player.getMainHandItem().getItem() instanceof ArenaRegionWand
                || player.getOffhandItem().getItem() instanceof ArenaRegionWand)) return;
        ArenaMaps.ArenaMap map = null;
        ArenaRegionWand.Selection selection = ArenaRegionWand.selection(player);
        if (selection != null && selection.a != null && selection.b != null && selection.dimension != null
                && selection.dimension.equals(player.level().dimension().location())) {
            try {
                map = ArenaMaps.ArenaMap.of("selection", selection.dimension, selection.a, selection.b, selection.axis);
            } catch (IllegalArgumentException ignored) { /* selection is incomplete for splitting */ }
        }
        if (map == null) map = selectedMap(player);
        if (map == null) return;
        try { sendPreview(player, map, false); }
        catch (IllegalArgumentException ignored) { /* cooldown, dimension, or safe size limit */ }
    }

    private static int preview(ServerPlayer player, String key) {
        try {
            ArenaMaps.ArenaMap map = ArenaMaps.get(player.server).get(key).orElse(null);
            if (map == null) throw new IllegalArgumentException("Карта не найдена: " + key);
            sendPreview(player, map, true);
            SELECTED_MAPS.put(player.getUUID(), map.key());
            return 1;
        } catch (IllegalArgumentException exception) {
            player.sendSystemMessage(Component.literal("Предпросмотр недоступен: " + exception.getMessage()));
            return 0;
        }
    }

    private static int previewSelection(ServerPlayer player) {
        try {
            ArenaRegionWand.Selection selection = ArenaRegionWand.selection(player);
            if (selection == null || selection.a == null || selection.b == null || selection.dimension == null)
                throw new IllegalArgumentException("Отметь два угла или загрузи карту.");
            if (!selection.dimension.equals(player.level().dimension().location()))
                throw new IllegalArgumentException("Перейди в измерение выбранных углов для предпросмотра.");
            sendPreview(player, ArenaMaps.ArenaMap.of("preview", selection.dimension, selection.a, selection.b, selection.axis), true);
            return 1;
        } catch (IllegalArgumentException | ArithmeticException exception) {
            player.sendSystemMessage(Component.literal("Предпросмотр недоступен: " + exception.getMessage()));
            return 0;
        }
    }

    private static void sendPreview(ServerPlayer player, ArenaMaps.ArenaMap map, boolean notify) {
        long now = player.serverLevel().getGameTime();
        Long prior = PREVIEW_AT.get(player.getUUID());
        if (prior != null && now - prior < PREVIEW_COOLDOWN_TICKS) throw new IllegalArgumentException("Подожди секунду перед следующим предпросмотром.");
        if (!map.dimension().equals(player.level().dimension().location()))
            throw new IllegalArgumentException("Предпросмотр показывается только в измерении карты: " + map.dimension());
        if (map.volume() > 64_000_000L) throw new IllegalArgumentException("Объём карты превышает безопасный предел предпросмотра.");
        ServerLevel level = player.serverLevel();
        double x0 = map.cornerA().getX(), x1 = (double) map.cornerB().getX() + 1;
        double y0 = map.cornerA().getY(), y1 = (double) map.cornerB().getY() + 1;
        double z0 = map.cornerA().getZ(), z1 = (double) map.cornerB().getZ() + 1;
        edge(player, level, x0, y0, z0, x1, y0, z0); edge(player, level, x0, y0, z1, x1, y0, z1);
        edge(player, level, x0, y1, z0, x1, y1, z0); edge(player, level, x0, y1, z1, x1, y1, z1);
        edge(player, level, x0, y0, z0, x0, y1, z0); edge(player, level, x0, y0, z1, x0, y1, z1);
        edge(player, level, x1, y0, z0, x1, y1, z0); edge(player, level, x1, y0, z1, x1, y1, z1);
        edge(player, level, x0, y0, z0, x0, y0, z1); edge(player, level, x1, y0, z0, x1, y0, z1);
        edge(player, level, x0, y1, z0, x0, y1, z1); edge(player, level, x1, y1, z0, x1, y1, z1);
        var region = map.region();
        boolean alongX = region.axis() == ArenaRegion.Axis.X;
        double splitX = alongX ? x0 + region.width() / 2 : x1;
        double splitZ = alongX ? z1 : z0 + region.depth() / 2;
        double fromX = alongX ? splitX : x0;
        double fromZ = alongX ? z0 : splitZ;
        edge(player, level, ParticleTypes.END_ROD, fromX, y0, fromZ, splitX, y0, splitZ);
        edge(player, level, ParticleTypes.END_ROD, fromX, y1, fromZ, splitX, y1, splitZ);
        edge(player, level, ParticleTypes.END_ROD, fromX, y0, fromZ, fromX, y1, fromZ);
        edge(player, level, ParticleTypes.END_ROD, splitX, y0, splitZ, splitX, y1, splitZ);
        double centerX = (x0 + x1) / 2, centerZ = (z0 + z1) / 2;
        level.sendParticles(player, ParticleTypes.FLAME, true, alongX ? (x0 + splitX) / 2 : centerX, y0 + .5,
                alongX ? centerZ : (z0 + splitZ) / 2, 1, 0, 0, 0, 0);
        level.sendParticles(player, ParticleTypes.SOUL_FIRE_FLAME, true, alongX ? (splitX + x1) / 2 : centerX, y0 + .5,
                alongX ? centerZ : (splitZ + z1) / 2, 1, 0, 0, 0, 0);
        PREVIEW_AT.put(player.getUUID(), now);
        String label = dimensions(map) + " · A " + ArenaRegionWand.position(map.cornerA())
                + " · B " + ArenaRegionWand.position(map.cornerB());
        if (notify) player.sendSystemMessage(Component.literal(label));
        else player.displayClientMessage(Component.literal(label), true);
    }

    private static void edge(ServerPlayer player, ServerLevel level,
                             double x0, double y0, double z0, double x1, double y1, double z1) {
        edge(player, level, ParticleTypes.HAPPY_VILLAGER, x0, y0, z0, x1, y1, z1);
    }

    private static void edge(ServerPlayer player, ServerLevel level, net.minecraft.core.particles.ParticleOptions kind,
                             double x0, double y0, double z0, double x1, double y1, double z1) {
        double dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
        int samples = Math.min(MAX_EDGE_SAMPLES, Math.max(1, (int) Math.ceil(Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))) / 2.0)));
        for (int i = 0; i <= samples; i++) {
            double t = (double) i / samples;
            level.sendParticles(player, kind, true,
                    x0 + dx * t, y0 + dy * t, z0 + dz * t, 1, 0, 0, 0, 0);
        }
    }

    private static int cancel(ServerPlayer player) {
        ArenaRegionWand.clear(player);
        SELECTED_MAPS.remove(player.getUUID());
        player.sendSystemMessage(Component.literal("Выбор региона и выбранная карта очищены."));
        return 1;
    }

    private static String dimensions(ArenaMaps.ArenaMap map) {
        return map.region().width() + "×" + map.height() + "×" + map.region().depth();
    }
}
