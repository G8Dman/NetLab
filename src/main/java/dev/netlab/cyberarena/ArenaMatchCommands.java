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

    private static LiteralArgumentBuilder<CommandSourceStack> duration(String name, boolean preparation) {
        return Commands.literal(name).then(Commands.argument("minutes", IntegerArgumentType.integer(1, 180))
                .executes(context -> execute(context, (match, ctx) -> {
                    match.duration(preparation, IntegerArgumentType.getInteger(ctx, "minutes"));
                    return "Длительность фазы сохранена";
                })));
    }

    public static void register(RegisterCommandsEvent event) {
        var ctf = Commands.literal("ctf").requires(source -> source.hasPermission(2));
        ctf.then(command("help", (match, context) -> """
                Cyber Arena · /netlab ctf
                map, arena <name>, create <name>, team create|add|remove|list|size
                spawn set <team>, duration preparation|attack <minutes>
                start, pause, resume, phase next, status, stop, reset"""));
        ctf.then(Commands.literal("create").then(Commands.argument("name", StringArgumentType.string())
                .executes(context -> execute(context, (match, ctx) -> {
                    var player = ctx.getSource().getPlayer();
                    match.create(name(ctx), player == null ? null : ArenaMapCommands.selectedMap(player));
                    return match.status();
                }))));
        ctf.then(Commands.literal("arena").then(Commands.argument("name", StringArgumentType.word())
                .suggests((context, builder) -> SharedSuggestionProvider.suggest(
                        ArenaMaps.get(context.getSource().getServer()).all().stream().map(ArenaMaps.ArenaMap::key), builder))
                .executes(context -> execute(context, (match, ctx) -> {
                    var map = ArenaMaps.get(ctx.getSource().getServer()).get(StringArgumentType.getString(ctx, "name"))
                            .orElseThrow(() -> new IllegalArgumentException("Арена не найдена"));
                    match.select(map);
                    return match.status();
                }))));
        ctf.then(Commands.literal("team")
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
        ctf.then(Commands.literal("spawn").then(Commands.literal("set").then(teamArgument()
                .executes(context -> execute(context, (match, ctx) -> {
                    match.spawn(team(ctx), ctx.getSource().getPlayerOrException());
                    return "Спавн команды сохранён";
                })))));
        ctf.then(Commands.literal("duration").then(duration("preparation", true)).then(duration("attack", false)));
        ctf.then(Commands.literal("sla").then(Commands.argument("seconds", IntegerArgumentType.integer(5, 3600))
                .executes(context -> execute(context, (match, ctx) -> {
                    match.sla(IntegerArgumentType.getInteger(ctx, "seconds")); return "SLA сохранён";
                }))));
        ctf.then(Commands.literal("station").then(Commands.literal("set")
                .then(teamArgument()).then(Commands.argument("role", StringArgumentType.word())
                .suggests((context, builder) -> SharedSuggestionProvider.suggest(new String[]{"access", "submit"}, builder))
                .executes(context -> execute(context, (match, ctx) -> {
                    var player = ctx.getSource().getPlayerOrException();
                    if (!(player.pick(6, 0, false) instanceof net.minecraft.world.phys.BlockHitResult hit))
                        throw new IllegalArgumentException("Смотри на устройство NetLab");
                    match.station(team(ctx), StringArgumentType.getString(ctx, "role"), player, hit.getBlockPos());
                    return "Игровая станция сохранена";
                })))));
        ctf.then(command("start", (match, ctx) -> { match.start(); return match.status(); }));
        ctf.then(command("pause", (match, ctx) -> { match.pause(); return match.status(); }));
        ctf.then(command("resume", (match, ctx) -> { match.resume(); return match.status(); }));
        ctf.then(Commands.literal("phase").then(command("next", (match, ctx) -> { match.next(); return match.status(); })));
        ctf.then(command("status", (match, ctx) -> match.status()));
        ctf.then(command("web", (match, ctx) -> "Панель судьи: http://127.0.0.1:"
                + Integer.getInteger("netlab.ctf.webPort", 8765) + "/?token=" + match.webToken()));
        ctf.then(command("stop", (match, ctx) -> { match.stop(); return match.status(); }));
        ctf.then(command("reset", (match, ctx) -> { match.reset(); return match.status(); }));
        event.getDispatcher().register(Commands.literal("netlab").then(ctf));
        var publicCtf = Commands.literal("ctf");
        publicCtf.then(Commands.literal("flag").then(Commands.literal("request")
                .executes(context -> execute(context, (match, ctx) -> {
                    ArenaGameService.request(ctx.getSource().getPlayerOrException()); return "Запрос принят";
                }))).then(command("submit", (match, ctx) -> match.submit(ctx.getSource().getPlayerOrException()))));
        publicCtf.then(command("scores", (match, ctx) -> match.scores().toString()));
        event.getDispatcher().register(Commands.literal("netlab").then(publicCtf));
    }
}
