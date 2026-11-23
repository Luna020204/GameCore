package com.ourserver.gamecore.claims;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.ourserver.gamecore.database.DatabaseManager;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * {@code /claim border on|off} (MS-107): while on, the edges of active claims near the player are
 * drawn all the time, green for claims they have a role in and red for others, in the colours of
 * {@code /claim show}. Off by default. The choice is kept in {@code player_settings}, so it survives
 * logging out and restarts.
 *
 * <p>Only UUIDs are kept. Drawing reads the in-memory {@link ClaimIndex} on the main thread; the
 * database is read on join and written on a change, off the main thread.
 */
public final class ClaimBorders implements Listener {

    // Claims outlined per drawing at most, nearest first, so a crowded area never floods the client.
    static final int MAX_CLAIMS = 8;
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final Component PLAYERS_ONLY = MINI_MESSAGE.deserialize("<red>Only players can use this command.");
    private static final Component SAVE_FAILED = MINI_MESSAGE.deserialize(
            "<red>Could not save your border setting. Please try again in a moment.");

    private final Plugin plugin;
    private final DatabaseManager database;
    private final ClaimIndex index;
    private final ClaimBorderSettings settings;
    private final Set<UUID> shown = ConcurrentHashMap.newKeySet();
    // Players whose saved choice is still being read since they joined. A command in the meantime wins.
    private final Set<UUID> loading = ConcurrentHashMap.newKeySet();
    private BukkitTask task;

    public ClaimBorders(Plugin plugin, DatabaseManager database, ClaimIndex index, ClaimBorderSettings settings) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.database = Objects.requireNonNull(database, "database");
        this.index = Objects.requireNonNull(index, "index");
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    /** Starts drawing. The timer is cancelled with the plugin's other tasks, or by {@link #stop()}. */
    public void start() {
        stop();
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::drawAll, settings.periodTicks(),
                settings.periodTicks());
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    /** {@code border}, {@code border on} and {@code border off}, for {@link ClaimCommand} to attach under {@code /claim}. */
    LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("border")
                .executes(context -> withPlayer(context, this::status))
                .then(Commands.literal("on").executes(context -> withPlayer(context, player -> set(player, true))))
                .then(Commands.literal("off").executes(context -> withPlayer(context, player -> set(player, false))));
    }

    private static int withPlayer(CommandContext<CommandSourceStack> context, Consumer<Player> action) {
        if (!(context.getSource().getSender() instanceof Player player)) {
            context.getSource().getSender().sendMessage(PLAYERS_ONLY);
            return 0;
        }
        action.accept(player);
        return Command.SINGLE_SUCCESS;
    }

    private void status(Player player) {
        player.sendMessage(MINI_MESSAGE.deserialize(shown.contains(player.getUniqueId())
                ? "<gray>Claim borders are <green>on</green>. Type <white>/claim border off</white> to hide them."
                : "<gray>Claim borders are <red>off</red>. Type <white>/claim border on</white> to always see nearby claim edges."));
    }

    private void set(Player player, boolean on) {
        UUID id = player.getUniqueId();
        loading.remove(id);
        long now = System.currentTimeMillis();
        whenDone(database.submit(connection -> {
            ClaimBorderStore.save(connection, id, on, now);
            return null;
        }), id, (online, ignored, failure) -> {
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING, "Could not save the claim border setting of " + id, failure);
                if (online != null) {
                    online.sendMessage(SAVE_FAILED);
                }
                return;
            }
            if (online != null) {
                apply(id, on);
                online.sendMessage(MINI_MESSAGE.deserialize(on
                        ? "<green>Claim borders on.</green> <gray>Nearby claim edges stay visible: green for yours, red for others."
                        + " It stays on after you log out."
                        : "<gray>Claim borders off. <white>/claim show</white> still outlines the claim you stand in."));
            }
        });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        shown.remove(id);
        loading.add(id);
        whenDone(database.submit(connection -> ClaimBorderStore.load(connection, id)), id, (online, saved, failure) -> {
            if (!loading.remove(id)) {
                return; // a command changed it meanwhile, or the player left
            }
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING, "Could not read the claim border setting of " + id, failure);
                return;
            }
            if (online != null) {
                apply(id, Boolean.TRUE.equals(saved));
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        shown.remove(id);
        loading.remove(id);
    }

    private void apply(UUID id, boolean on) {
        if (on) {
            shown.add(id);
        } else {
            shown.remove(id);
        }
    }

    private void drawAll() {
        long now = System.currentTimeMillis();
        for (UUID id : shown) {
            Player player = plugin.getServer().getPlayer(id);
            if (player == null) {
                shown.remove(id);
                continue;
            }
            Location here = player.getLocation();
            List<ActiveClaim> nearby = index.near(here.getWorld().getUID(), here.getBlockX(), here.getBlockZ(),
                    settings.radius(), now);
            for (ActiveClaim active : nearby.subList(0, Math.min(MAX_CLAIMS, nearby.size()))) {
                ClaimOutline.draw(player, active.claim().area(), kind(active, id));
            }
        }
    }

    static ClaimOutline.Kind kind(ActiveClaim active, UUID viewer) {
        return active.roleOf(viewer) == ClaimRole.VISITOR ? ClaimOutline.Kind.OTHER_CLAIM : ClaimOutline.Kind.OWN_CLAIM;
    }

    /** Whether this player currently sees claim borders all the time. */
    boolean isShown(UUID player) {
        return shown.contains(player);
    }

    private interface Done<T> {
        void accept(Player online, T value, Throwable failure);
    }

    // Brings a database result back to the main thread, with the player if they are still online.
    private <T> void whenDone(CompletableFuture<T> future, UUID id, Done<T> done) {
        future.whenComplete((value, failure) -> {
            try {
                plugin.getServer().getScheduler().runTask(plugin,
                        () -> done.accept(plugin.getServer().getPlayer(id), value, failure));
            } catch (RuntimeException ignored) {
                // The plugin is being disabled; nobody is waiting for the answer.
            }
        });
    }
}
