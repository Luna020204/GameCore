package com.ourserver.gamecore.performance;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@code /gcperf [minutes]}: the last minutes of server ticks, newest first, for operators during a
 * playtest. Reads only the monitor's memory, on the main thread.
 */
public final class PerformanceCommand {

    public static final String NAME = "gcperf";
    public static final String PERMISSION = "gamecore.admin";
    public static final String DESCRIPTION = "Shows recent server tick times and stalls";
    static final int DEFAULT_MINUTES = 10;

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final TickMonitor monitor;
    private final Plugin plugin;

    public PerformanceCommand(TickMonitor monitor, Plugin plugin) {
        this.monitor = Objects.requireNonNull(monitor, "monitor");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> show(context.getSource(), DEFAULT_MINUTES))
                .then(Commands.argument("minutes", IntegerArgumentType.integer(1, TickRecorder.KEPT_MINUTES))
                        .executes(context -> show(context.getSource(), IntegerArgumentType.getInteger(context, "minutes"))))
                .build();
    }

    private int show(CommandSourceStack source, int minutes) {
        TickRecorder recorder = monitor.recorder();
        source.getSender().sendMessage(report(recorder.inProgress(), recorder.recent(minutes), monitor.stallMillis()));
        return Command.SINGLE_SUCCESS;
    }

    static Component report(Optional<TickMinute> inProgress, List<TickMinute> newestFirst, long stallMillis) {
        StringBuilder text = new StringBuilder("<gold>Server ticks</gold> <gray>(UTC, newest first; a stall is a tick of "
                + stallMillis + " ms or more)");
        if (inProgress.isEmpty() && newestFirst.isEmpty()) {
            return MINI_MESSAGE.deserialize(text.append("\n<yellow>No ticks recorded yet.").toString());
        }
        inProgress.ifPresent(minute -> text.append("\n").append(line(minute, true)));
        for (TickMinute minute : newestFirst) {
            text.append("\n").append(line(minute, false));
        }
        return MINI_MESSAGE.deserialize(text.toString());
    }

    static String line(TickMinute minute, boolean running) {
        String tps = running ? "<gray>TPS -" : (minute.tps() < 19.0 ? "<red>" : "<green>") + "TPS " + TickMinute.format(minute.tps());
        return "<white>" + minute.clock() + (running ? " <dark_gray>(now)" : "") + "</white> " + tps
                + " <gray>avg " + TickMinute.format(minute.averageMillis()) + " ms, max "
                + TickMinute.format(minute.maxMillis()) + " ms, slow " + minute.slowTicks() + ", "
                + (minute.stalls() > 0 ? "<red>stalls " + minute.stalls() + "</red>" : "stalls 0")
                + ", players " + minute.maxPlayers();
    }
}
