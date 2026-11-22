package com.ourserver.gamecore.playtest;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * {@code /playtest report} and {@code /playtest csv} (GDD 9.5): how long each player took from
 * first join to each step of the play loop. Admins only. {@code csv} writes the same data to
 * {@code playtest/report-<UTC time>.csv} in the plugin folder.
 */
public final class PlaytestCommand {

    public static final String PERMISSION = "gamecore.admin";
    public static final String NAME = "playtest";
    public static final String DESCRIPTION = "Shows playtest timings for each player";

    // More is cut off in chat; the CSV has everyone.
    static final int CHAT_LIMIT = 15;
    private static final DateTimeFormatter FILE_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final PlaytestLog log;
    private final Plugin plugin;

    public PlaytestCommand(PlaytestLog log, Plugin plugin) {
        this.log = Objects.requireNonNull(log, "log");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .then(Commands.literal("report").executes(context -> report(context.getSource().getSender())))
                .then(Commands.literal("csv").executes(context -> csv(context.getSource().getSender())))
                .build();
    }

    private int report(CommandSender sender) {
        withReport(sender, rows -> sender.sendMessage(chat(rows)));
        return Command.SINGLE_SUCCESS;
    }

    private int csv(CommandSender sender) {
        withReport(sender, rows -> {
            String text = PlaytestReportFormat.csv(rows);
            Path file = plugin.getDataFolder().toPath().resolve("playtest")
                    .resolve("report-" + FILE_TIME.format(Instant.now()) + ".csv");
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
                Component reply;
                try {
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, text, StandardCharsets.UTF_8);
                    reply = Component.text("Wrote " + rows.size() + " player(s) to "
                            + plugin.getDataFolder().toPath().relativize(file).toString().replace('\\', '/'),
                            NamedTextColor.GREEN);
                } catch (IOException e) {
                    plugin.getLogger().log(Level.WARNING, "Could not write the playtest report", e);
                    reply = Component.text("Could not write the playtest report. See the server log.", NamedTextColor.RED);
                }
                Component message = reply;
                runOnMain(() -> sender.sendMessage(message));
            });
        });
        return Command.SINGLE_SUCCESS;
    }

    // Reads the report on the database thread, then hands it over on the main thread.
    private void withReport(CommandSender sender, Consumer<List<PlaytestRow>> then) {
        log.report().whenComplete((rows, failure) -> runOnMain(() -> {
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING, "/" + NAME + " could not read the report", failure);
                sender.sendMessage(Component.text("Could not read the playtest report. Please try again.", NamedTextColor.RED));
            } else {
                then.accept(rows);
            }
        }));
    }

    private void runOnMain(Runnable task) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, task);
        } catch (RuntimeException e) {
            // The plugin is disabling; nobody is left to answer.
        }
    }

    static Component chat(List<PlaytestRow> rows) {
        Component text = Component.text("Playtest timings", NamedTextColor.GOLD)
                .append(Component.text(" (time after first join)", NamedTextColor.DARK_GRAY));
        if (rows.isEmpty()) {
            return text.append(Component.newline()).append(Component.text("No players yet.", NamedTextColor.YELLOW));
        }
        for (PlaytestRow row : rows.subList(0, Math.min(rows.size(), CHAT_LIMIT))) {
            text = text.append(Component.newline()).append(line(row));
        }
        if (rows.size() > CHAT_LIMIT) {
            text = text.append(Component.newline()).append(Component.text("... and " + (rows.size() - CHAT_LIMIT)
                    + " more. Use /" + NAME + " csv for everyone.", NamedTextColor.GRAY));
        }
        return text;
    }

    static Component line(PlaytestRow row) {
        Component line = Component.text(row.name(), NamedTextColor.WHITE)
                .append(Component.text(" joined " + PlaytestReportFormat.joined(row.firstSeenAt()) + ":", NamedTextColor.GRAY));
        for (PlaytestMilestone milestone : PlaytestMilestone.values()) {
            OptionalLong elapsed = row.elapsed(milestone);
            line = line.append(Component.text(" " + milestone.label() + " ", NamedTextColor.GRAY))
                    .append(elapsed.isPresent()
                            ? Component.text(PlaytestReportFormat.elapsed(elapsed.getAsLong()), NamedTextColor.GREEN)
                            : Component.text("-", NamedTextColor.DARK_GRAY));
        }
        return line;
    }
}
