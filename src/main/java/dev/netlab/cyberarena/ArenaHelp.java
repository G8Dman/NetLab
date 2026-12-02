package dev.netlab.cyberarena;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;

import java.util.List;

final class ArenaHelp {
    private static final String PREFIX = "/netlab ctf ";
    private static final List<Page> PAGES = List.of(
            new Page("setup", "Быстрый старт", true, """
                    1. Выдай топор, отметь углы вместе с полом арены и сохрани карту.
                    /netlab ctf map
                    /netlab ctf map save <ключ>
                    2. Создай лобби и укажи карту. Добавь две команды, игроков и спавны.
                    /netlab ctf create <название>
                    /netlab ctf arena <ключ>
                    3. Назначь центральный сервер за границей, сервер сдачи и два ПК на каждой половине.
                    4. Подключи порты A и B к своим половинам и назначь IP. Проверь состав команд и стартуй.
                    /netlab ctf start"""),
            new Page("map", "Арена", true, """
                    /netlab ctf map
                    Топор региона: ЛКМ — угол A, ПКМ — угол B. Shift + ПКМ — ось деления.
                    /netlab ctf map axis <auto|x|z>
                    /netlab ctf map preview [ключ]
                    /netlab ctf map info [ключ]
                    /netlab ctf map save <ключ>
                    /netlab ctf map list
                    /netlab ctf map load <ключ>
                    /netlab ctf map delete <ключ>
                    /netlab ctf map cancel
                    /netlab ctf arena <ключ>
                    Последняя команда привязывает сохранённую карту к текущему лобби."""),
            new Page("teams", "Команды", true, """
                    /netlab ctf team create <команда>
                    Первая команда занимает половину с меньшей координатой по оси деления, вторая — оставшуюся.
                    /netlab ctf team size <1–12>
                    Размер каждой команды, по умолчанию 3. Для проверки вдвоём поставь 1.
                    /netlab ctf team add <команда> <игрок>
                    /netlab ctf team remove <игрок>
                    /netlab ctf team list
                    /netlab ctf spawn set <команда>
                    Для спавна встань на свободное место внутри половины команды."""),
            new Page("network", "Серверы и сеть", true, """
                    Выдай блоки и поставь центральный сервер за границей арены в том же измерении.
                    /give @s netlab:ctf_central_server
                    /give @s netlab:ctf_team_server 2
                    Наводи прицел на регистрируемый блок.
                    /netlab ctf server central set
                    /netlab ctf server team set <команда>
                    /netlab ctf endpoint add <команда>
                    /netlab ctf station set <команда> service
                    /netlab ctf endpoint remove
                    access и service — разные включённые ПК. Сдача флага идёт через командный сервер.
                    Красный порт A подключи к первой половине, синий порт B — ко второй.
                    /netlab ctf server central ip <команда> <IPv4> <маска> [шлюз]
                    /netlab ctf server central status
                    Для теста используй одну подсеть. Например, портам назначь 10.0.0.10 и 10.0.0.11 с маской 255.255.255.0.
                    /netlab ctf station set <команда> <access|service|submit>
                    Эта команда также назначает любую из трёх ролей по прицелу."""),
            new Page("match", "Управление матчем", true, """
                    /netlab ctf create <название>
                    /netlab ctf status
                    /netlab ctf start
                    Перед стартом проверь, что игроки онлайн, станции и серверы загружены, а порты A и B подключены.
                    /netlab ctf pause
                    /netlab ctf resume
                    /netlab ctf phase next
                    Переводит матч из подготовки в захват флага, а из захвата — к итогам.
                    /netlab ctf stop
                    /netlab ctf export
                    /netlab ctf reset
                    Сброс восстанавливает арену и исходные вещи игроков.
                    /netlab ctf web
                    Выдаёт ссылку судьи.
                    /netlab ctf web admin
                    /netlab ctf web judge
                    /netlab ctf web participant <игрок>
                    /netlab ctf web spectator
                    /netlab ctf web revoke
                    Последняя команда отзывает все ссылки текущего матча.
                    /netlab ctf observe <игрок>
                    /netlab ctf observe off
                    Камера оператора в режиме Spectator вне команды. Видео игроков доступно в панели судьи после согласия."""),
            new Page("rules", "Таймер и очки", true, """
                    /netlab ctf duration preparation <минуты>
                    /netlab ctf duration attack <минуты>
                    Допустимо 1–180 минут. По умолчанию 30 и 45 минут.
                    /netlab ctf sla <секунды>
                    Порог длительного простоя 5–3600 секунд.
                    /netlab ctf sla interval <секунды>
                    Интервал проверок 5–120 секунд, по умолчанию 10.
                    /netlab ctf points <network|service|flag|outage> <0–10000>
                    Готовность сети 100, доступ к службе 150, запись флага 300, штраф за минуту простоя 10.
                    /netlab ctf timeout score
                    /netlab ctf timeout draw
                    По таймеру можно определить результат по очкам или объявить ничью.
                    /netlab ctf equipment list
                    /netlab ctf equipment deny <ID предмета>
                    /netlab ctf equipment allow <ID предмета>"""),
            new Page("play", "Как играть", false, """
                    PREPARATION — собери сеть своей команды. Проверь пинг до своего порта центрального сервера.
                    ПКМ с сумкой инженера — каталог с категориями, избранным и недавними выдачами.
                    Shift + ПКМ мультикабелем по воздуху — меню выбора. Обычный ПКМ листает режимы.
                    ATTACK — возьми пустую CTF-флешку в основную руку и нажми ПКМ по своему ПК access.
                    Стой у ПК и держи флешку, пока не закончится запись. Нужен обмен со службой соперника.
                    Открой свой командный сервер пустой рукой, вставь флешку и нажми «Сдать флаг».
                    Побеждает команда, первой сдавшая действительный флаг соперника.
                    /netlabcast start [ширина] [кадров/с] добровольно передаёт экран Minecraft судье.
                    /netlabcast stop прекращает передачу. Камеру можно подключить отдельно по личной ссылке участника.""")
    );

    private record Page(String key, String title, boolean admin, String content) {}

    private ArenaHelp() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        var help = Commands.literal("help").executes(context -> show(context.getSource(), null));
        for (var page : PAGES) {
            var topic = Commands.literal(page.key()).executes(context -> show(context.getSource(), page));
            if (page.admin()) topic.requires(source -> source.hasPermission(2));
            help.then(topic);
        }
        return help;
    }

    private static int show(CommandSourceStack source, Page page) {
        boolean admin = source.hasPermission(2);
        if (!admin && page == null) page = PAGES.getLast();
        var title = Component.literal("NetLab · Cyber Arena").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD);
        if (page != null) title.append(Component.literal("  /  " + page.title()).withStyle(ChatFormatting.WHITE));
        source.sendSuccess(() -> title, false);
        if (admin) {
            var menu = Component.empty();
            for (var item : PAGES) {
                String command = PREFIX + "help " + item.key();
                menu.append(Component.literal("[" + item.title() + "] ").withStyle(style -> style
                        .withColor(ChatFormatting.AQUA)
                        .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(command)))));
            }
            source.sendSuccess(() -> menu, false);
        }
        if (page == null) {
            source.sendSuccess(() -> Component.literal("Выбери раздел или введи /netlab ctf help setup.").withStyle(ChatFormatting.GRAY), false);
            return 1;
        }
        for (String line : page.content().lines().toList()) {
            source.sendSuccess(() -> line.startsWith("/") ? commandLine(line) : Component.literal(line).withStyle(ChatFormatting.GRAY), false);
        }
        return 1;
    }

    private static Component commandLine(String usage) {
        int arguments = usage.indexOf('<');
        if (arguments < 0) arguments = usage.indexOf('[');
        String suggestion = arguments < 0 ? usage : usage.substring(0, arguments);
        return Component.literal(usage).withStyle(style -> style.withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, suggestion))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Вставить команду в чат"))));
    }
}
