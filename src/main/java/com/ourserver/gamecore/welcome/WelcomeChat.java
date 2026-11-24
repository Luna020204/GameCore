package com.ourserver.gamecore.welcome;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The chat welcome: when a player joins the server for the first time, the lines of
 * {@link WelcomeMessage} arrive in their own chat one after another,
 * {@link WelcomeSettings#lineIntervalTicks()} apart, and stay there. Returning players do not get it
 * again; operators can replay it to themselves with {@code /gcwelcome}. Nobody else sees it, and it
 * uses no title, action bar, particles or sound. Quitting stops it; so does disabling the plugin
 * ({@link #stopAll()}). Main thread; players are kept by UUID only.
 */
public final class WelcomeChat implements Listener {

    /** Ticks after joining before the first line, so it lands below the join messages. */
    static final long START_DELAY_TICKS = 10;

    private final WelcomeSettings settings;
    private final List<Component> lines;
    private final WelcomeSessions sessions;

    public WelcomeChat(Plugin plugin, WelcomeSettings settings) {
        this(settings, new WelcomeSessions(
                (delay, period, step) -> {
                    BukkitTask task = plugin.getServer().getScheduler().runTaskTimer(plugin, step, delay, period);
                    return task::cancel;
                },
                id -> Optional.ofNullable(plugin.getServer().getPlayer(id))
                        .filter(Player::isOnline)
                        .map(player -> (Consumer<Component>) player::sendMessage)));
    }

    WelcomeChat(WelcomeSettings settings, WelcomeSessions sessions) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.lines = WelcomeMessage.lines(settings.serverName());
    }

    public WelcomeSettings settings() {
        return settings;
    }

    /** Shows the welcome to {@code player} now, whether or not it is on for joins ({@code /gcwelcome}). */
    public void preview(UUID player) {
        sessions.start(player, lines, 0, settings.lineIntervalTicks());
    }

    /**
     * Plays the welcome to a player joining for the first time, and to nobody else.
     *
     * <p>{@link Player#hasPlayedBefore()} is false only while the world has no saved data for the player,
     * which the server writes when they leave. So someone who played before this feature existed is not
     * new, a player who rejoins is not new even if they left during their welcome, and nothing is stored
     * by GameCore for it.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (settings.enabled() && !player.hasPlayedBefore()) {
            sessions.start(player.getUniqueId(), lines, START_DELAY_TICKS, settings.lineIntervalTicks());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        sessions.stop(event.getPlayer().getUniqueId());
    }

    public void stopAll() {
        sessions.stopAll();
    }
}
