package com.ourserver.gamecore.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.database.DatabaseBackups;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

/**
 * Scheduled database backups (GDD 10.3), and {@code /gcbackup} for an admin to make one now.
 * One backup runs at a time; a scheduled one that comes while another runs is skipped.
 */
public final class BackupCommand {

    public static final String PERMISSION = "gamecore.admin";
    public static final String NAME = "gcbackup";
    public static final String DESCRIPTION = "Backs up the GameCore database now";

    private final DatabaseBackups backups;
    private final Plugin plugin;
    private final AtomicBoolean running = new AtomicBoolean();

    public BackupCommand(DatabaseBackups backups, Plugin plugin) {
        this.backups = Objects.requireNonNull(backups, "backups");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    /** Starts a backup every {@code minutes}, the first one {@code minutes} after now. Cancelled with the plugin's tasks. */
    public void schedule(int minutes) {
        long ticks = minutes * 60L * 20L;
        plugin.getServer().getScheduler().runTaskTimer(plugin, () -> run(null), ticks, ticks);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> {
                    run(context.getSource().getSender());
                    return Command.SINGLE_SUCCESS;
                })
                .build();
    }

    // sender is null for a scheduled backup.
    private void run(CommandSender sender) {
        if (!running.compareAndSet(false, true)) {
            if (sender != null) {
                sender.sendMessage(Component.text("A backup is already running.", NamedTextColor.YELLOW));
            }
            return;
        }
        backups.backup().whenComplete((result, failure) -> {
            running.set(false);
            Component reply;
            if (failure != null) {
                plugin.getLogger().log(Level.SEVERE, "Database backup failed", failure);
                reply = Component.text("Database backup failed. See the server log.", NamedTextColor.RED);
            } else {
                String text = "Backed up the database (schema " + result.schemaVersion() + ", "
                        + size(result.sizeBytes()) + ") to backups/" + result.file().getFileName();
                plugin.getLogger().info(text);
                reply = Component.text(text, NamedTextColor.GREEN);
            }
            if (sender != null) {
                try {
                    plugin.getServer().getScheduler().runTask(plugin, () -> sender.sendMessage(reply));
                } catch (RuntimeException e) {
                    // The plugin is disabling.
                }
            }
        });
    }

    static String size(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024));
    }
}
