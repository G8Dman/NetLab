package dev.netlab.cyberarena;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

public final class ArenaMatchCommands {
    private ArenaMatchCommands() {}

    @FunctionalInterface
    private interface Action {
        String run(ArenaMatchStore match, CommandContext<CommandSourceStack> context)
                throws com.mojang.brigadier.exceptions.CommandSyntaxException;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> command(String name, Action action) {
        return Commands.literal(name).executes(context -> execute(context, action));
    }

    private static int execute(CommandContext<CommandSourceStack> context, Action action)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var source = context.getSource();
        try {
            String result = action.run(ArenaMatchStore.get(source.getServer()), context);
            source.sendSuccess(() -> Component.literal(result), false);
            return 1;
        } catch (IllegalArgumentException | IllegalStateException error) {
            source.sendFailure(Component.literal(error.getMessage()));
            return 0;
        }
    }

    private static String name(CommandContext<CommandSourceStack> context) {
        String value = StringArgumentType.getString(context, "name");
        if (!value.matches("[\\p{L}\\p{N}_-]{1,32}"))
            throw new IllegalArgumentException("Название от 1 до 32 букв, цифр, подчёркиваний или дефисов");
        return value;
    }

    private static String team(CommandContext<CommandSourceStack> context) {
        return StringArgumentType.getString(context, "team");
    }

    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, String> teamArgument() {
        return Commands.argument("team", StringArgumentType.string()).suggests((context, builder) ->
                SharedSuggestionProvider.suggest(ArenaMatchStore.get(context.getSource().getServer()).teams()
                        .stream().map(StringArgumentType::escapeIfRequired), builder));
    }

    private static String centralIp(ArenaMatchStore match, CommandContext<CommandSourceStack> context, String gateway) {
        match.centralIp(team(context), StringArgumentType.getString(context, "address"),
                StringArgumentType.getString(context, "mask"), gateway);
        return match.centralStatus();
    }

    private static net.minecraft.core.BlockPos aimedBlock(net.minecraft.server.level.ServerPlayer player) {
        if (!(player.pick(6, 0, false) instanceof net.minecraft.world.phys.BlockHitResult hit)
                || hit.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK)
            throw new IllegalArgumentException("Наведи прицел на нужный блок");
        return hit.getBlockPos();
    }

    private static LiteralArgumentBuilder<CommandSourceStack> duration(String name, boolean preparation) {
        return Commands.literal(name).then(Commands.argument("minutes", IntegerArgumentType.integer(1, 180))
                .executes(context -> execute(context, (match, ctx) -> {
                    match.duration(preparation, IntegerArgumentType.getInteger(ctx, "minutes"));
                    return "Длительность фазы сохранена";
                })));
    }

    private static void admin(LiteralArgumentBuilder<CommandSourceStack> root,
                              LiteralArgumentBuilder<CommandSourceStack> command) {
        root.then(command.requires(source -> source.hasPermission(2)));
    }

    public static void register(RegisterCommandsEvent event) {
        var ctf = Commands.literal("ctf").then(ArenaHelp.command());
        admin(ctf, Commands.literal("create").then(Commands.argument("name", StringArgumentType.string())
                .executes(context -> execute(context, (match, ctx) -> {
                    var player = ctx.getSource().getPlayer();
                    match.create(name(ctx), player == null ? null : ArenaMapCommands.selectedMap(player));
                    return match.status();
                }))));
        admin(ctf, Commands.literal("arena").then(Commands.argument("name", StringArgumentType.word())
                .suggests((context, builder) -> SharedSuggestionProvider.suggest(
                        ArenaMaps.get(context.getSource().getServer()).all().stream().map(ArenaMaps.ArenaMap::key), builder))
                .executes(context -> execute(context, (match, ctx) -> {
                    var map = ArenaMaps.get(ctx.getSource().getServer()).get(StringArgumentType.getString(ctx, "name"))
                            .orElseThrow(() -> new IllegalArgumentException("Арена не найдена"));
                    match.select(map);
                    return match.status();
                }))));
        admin(ctf, Commands.literal("team")
                .then(Commands.literal("create").then(Commands.argument("name", StringArgumentType.string())
                        .executes(context -> execute(context, (match, ctx) -> { match.teamCreate(name(ctx)); return match.roster(); }))))
                .then(Commands.literal("add").then(teamArgument().then(Commands.argument("player", EntityArgument.player())
                        .executes(context -> execute(context, (match, ctx) -> {
                            match.enroll(team(ctx), EntityArgument.getPlayer(ctx, "player"));
                            return match.roster();
                        })))))
                .then(Commands.literal("remove").then(Commands.argument("player", EntityArgument.player())
                        .executes(context -> execute(context, (match, ctx) -> {
                            match.remove(EntityArgument.getPlayer(ctx, "player"));
                            return match.roster();
                        }))))
                .then(Commands.literal("size").then(Commands.argument("players", IntegerArgumentType.integer(1, 12))
                        .executes(context -> execute(context, (match, ctx) -> {
                            match.size(IntegerArgumentType.getInteger(ctx, "players"));
                            return match.roster();
                        }))))
                .then(command("list", (match, ctx) -> match.roster())));
        admin(ctf, Commands.literal("spawn").then(Commands.literal("set").then(teamArgument()
                .executes(context -> execute(context, (match, ctx) -> {
                    match.spawn(team(ctx), ctx.getSource().getPlayerOrException());
                    return "Спавн команды сохранён";
                })))));
        admin(ctf, Commands.literal("duration").then(duration("preparation", true)).then(duration("attack", false)));
        admin(ctf, Commands.literal("sla")
                .then(Commands.argument("seconds", IntegerArgumentType.integer(5, 3600))
                        .executes(context -> execute(context, (match, ctx) -> {
                            match.sla(IntegerArgumentType.getInteger(ctx, "seconds"));
                            return "Порог простоя SLA сохранён";
                        })))
                .then(Commands.literal("interval").then(Commands.argument("seconds", IntegerArgumentType.integer(5, 120))
                        .executes(context -> execute(context, (match, ctx) -> {
                            match.slaInterval(IntegerArgumentType.getInteger(ctx, "seconds"));
                            return "Интервал проверок SLA сохранён";
                        })))));
        admin(ctf, Commands.literal("points").then(Commands.argument("event", StringArgumentType.word())
                .suggests((context, builder) -> SharedSuggestionProvider.suggest(new String[]{"network", "service", "flag", "outage"}, builder))
                .then(Commands.argument("amount", IntegerArgumentType.integer(0, 10000))
                        .executes(context -> execute(context, (match, ctx) -> {
                            match.points(StringArgumentType.getString(ctx, "event"), IntegerArgumentType.getInteger(ctx, "amount"));
                            return "Баллы события сохранены";
                        })))));
        admin(ctf, Commands.literal("timeout")
                .then(command("score", (match, ctx) -> { match.timeoutOutcome(false); return "Итог по очкам"; }))
                .then(command("draw", (match, ctx) -> { match.timeoutOutcome(true); return "Ничья при истечении времени"; })));
        admin(ctf, Commands.literal("equipment")
                .then(command("list", (match, ctx) -> match.equipmentStatus()))
                .then(equipment("deny", false)).then(equipment("allow", true)));
        admin(ctf, Commands.literal("station").then(Commands.literal("set")
                .then(teamArgument()).then(Commands.argument("role", StringArgumentType.word())
                .suggests((context, builder) -> SharedSuggestionProvider.suggest(new String[]{"access", "service", "submit"}, builder))
                .executes(context -> execute(context, (match, ctx) -> {
                    var player = ctx.getSource().getPlayerOrException();
                    match.station(team(ctx), StringArgumentType.getString(ctx, "role"), player, aimedBlock(player));
                    return "Игровая станция сохранена";
                })))));
        admin(ctf, Commands.literal("server")
                .then(Commands.literal("central")
                        .then(command("set", (match, ctx) -> {
                            var player = ctx.getSource().getPlayerOrException();
                            match.central(player, aimedBlock(player));
                            return "Центральный CTF-сервер назначен";
                        }))
                        .then(command("status", (match, ctx) -> match.centralStatus()))
                        .then(Commands.literal("ip").then(teamArgument()
                                .then(Commands.argument("address", StringArgumentType.word())
                                        .then(Commands.argument("mask", StringArgumentType.word())
                                                .executes(ctx -> execute(ctx, (match, context) -> centralIp(match, context, "")))
                                                .then(Commands.argument("gateway", StringArgumentType.word())
                                                        .executes(ctx -> execute(ctx, (match, context) -> centralIp(match, context,
                                                                StringArgumentType.getString(context, "gateway"))))))))))
                .then(Commands.literal("team").then(Commands.literal("set").then(teamArgument()
                        .executes(context -> execute(context, (match, ctx) -> {
                            var player = ctx.getSource().getPlayerOrException();
                            match.station(team(ctx), "submit", player, aimedBlock(player));
                            return "Командный CTF-сервер назначен";
                        }))))));
        admin(ctf, Commands.literal("endpoint").then(Commands.literal("add").then(teamArgument()
                .executes(context -> execute(context, (match, ctx) -> {
                    var player = ctx.getSource().getPlayerOrException();
                    match.station(team(ctx), "access", player, aimedBlock(player));
                    return "Точка подключения CTF назначена";
                })))).then(command("remove", (match, ctx) -> {
                    var player = ctx.getSource().getPlayerOrException();
                    match.removeEndpoint(player, aimedBlock(player));
                    return "Точка подключения CTF удалена";
                })));
        admin(ctf, command("start", (match, ctx) -> { match.start(); return match.status(); }));
        admin(ctf, command("pause", (match, ctx) -> { match.pause(); return match.status(); }));
        admin(ctf, command("resume", (match, ctx) -> { match.resume(); return match.status(); }));
        admin(ctf, Commands.literal("phase").then(command("next", (match, ctx) -> { match.next(); return match.status(); })));
        admin(ctf, command("status", (match, ctx) -> match.status()));
        admin(ctf, webRole("web", ArenaWebAccess.Role.JUDGE)
                .then(webRole("admin", ArenaWebAccess.Role.ADMINISTRATOR))
                .then(webRole("judge", ArenaWebAccess.Role.JUDGE))
                .then(webRole("spectator", ArenaWebAccess.Role.SPECTATOR))
                .then(Commands.literal("participant").then(Commands.argument("player", EntityArgument.player())
                        .executes(context -> webLink(context.getSource(), ArenaWebAccess.Role.PARTICIPANT,
                                EntityArgument.getPlayer(context, "player").getUUID()))))
                .then(command("revoke", (match, ctx) -> {
                    match.revokeWebAccess();
                    return "Все ссылки доступа к веб-панели отозваны";
                })));
        admin(ctf, Commands.literal("observe")
                .then(command("off", (match, ctx) -> {
                    var observer = ctx.getSource().getPlayerOrException();
                    observer.setCamera(observer);
                    return "Камера наблюдения отключена";
                }))
                .then(Commands.argument("player", EntityArgument.player())
                        .executes(context -> execute(context, (match, ctx) -> {
                            var observer = ctx.getSource().getPlayerOrException();
                            var target = EntityArgument.getPlayer(ctx, "player");
                            if (!observer.isSpectator() || match.participant(observer))
                                throw new IllegalArgumentException("Для наблюдения зайди оператором в режиме Spectator вне команды");
                            if (!match.participant(target) || !match.protectedAt(target.serverLevel(), target.blockPosition())
                                    || match.state() == MatchClock.State.FINISHED || match.terrainBusy())
                                throw new IllegalArgumentException("Игрок должен участвовать в текущем матче и находиться на арене");
                            observer.setCamera(target);
                            return "Камера наблюдения подключена. Для выхода используй /netlab ctf observe off";
                        }))));
        admin(ctf, command("stop", (match, ctx) -> { match.stop(); return match.status(); }));
        admin(ctf, command("reset", (match, ctx) -> { match.reset(); return match.status(); }));
        admin(ctf, command("export", (match, ctx) -> match.export()));
        event.getDispatcher().register(Commands.literal("netlab").then(ctf));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> webRole(String name, ArenaWebAccess.Role role) {
        return Commands.literal(name).executes(context -> webLink(context.getSource(), role, null));
    }

    private static int webLink(CommandSourceStack source, ArenaWebAccess.Role role, java.util.UUID participant) {
        try {
            int port = Integer.getInteger("netlab.ctf.webPort", 8765);
            if (port == 0) throw new IllegalArgumentException("Веб-панель выключена в настройках сервера");
            String label = switch (role) {
                case ADMINISTRATOR -> "Панель администратора";
                case JUDGE -> "Панель судьи";
                case PARTICIPANT -> "Панель участника";
                case SPECTATOR -> "Панель зрителя";
            };
            String url = ArenaWeb.baseUrl(port) + "/#token="
                    + ArenaWebAccess.issue(ArenaMatchStore.get(source.getServer()), role, participant);
            source.sendSuccess(() -> Component.literal(label + " · ").append(Component.literal(url).withStyle(style -> style
                    .withUnderlined(true).withColor(net.minecraft.ChatFormatting.AQUA)
                    .withClickEvent(new net.minecraft.network.chat.ClickEvent(net.minecraft.network.chat.ClickEvent.Action.OPEN_URL, url)))), false);
            return 1;
        } catch (IllegalArgumentException error) {
            source.sendFailure(Component.literal(error.getMessage()));
            return 0;
        }
    }

    private static LiteralArgumentBuilder<CommandSourceStack> equipment(String name, boolean allowed) {
        return Commands.literal(name).then(Commands.argument("item", net.minecraft.commands.arguments.ResourceLocationArgument.id())
                .suggests((context, builder) -> SharedSuggestionProvider.suggestResource(
                        ArenaBagItem.catalog().stream().map(net.minecraft.core.registries.BuiltInRegistries.ITEM::getKey), builder))
                .executes(context -> execute(context, (match, ctx) -> {
                    match.equipment(net.minecraft.commands.arguments.ResourceLocationArgument.getId(ctx, "item"), allowed);
                    return match.equipmentStatus();
                })));
    }
}
