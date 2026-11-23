package com.ourserver.gamecore.sidebar;

import com.ourserver.gamecore.claims.ClaimIndex;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.WalletService;
import io.papermc.paper.scoreboard.numbers.NumberFormat;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;

/**
 * The sidebar on the right of the screen (MS-108): the server name, the player's balance, how many
 * active claims they own, and a footer. Each player gets a scoreboard of their own.
 *
 * <ul>
 *   <li>The balance is read with {@link WalletService#wallet}, which never creates a wallet, on the
 *       database thread; the claims come from the in-memory {@link ClaimIndex}. Every scoreboard call
 *       runs on the main thread.</li>
 *   <li>Every shown sidebar is refreshed every {@code sidebar.refresh-seconds}, and once on join.</li>
 *   <li>Another plugin's scoreboard is never replaced: a player who already has one when they join
 *       gets no sidebar, and a sidebar replaced later is dropped for that login.</li>
 *   <li>Only UUIDs are kept; everything of a player is forgotten when they quit.</li>
 * </ul>
 */
public final class BalanceSidebar implements Listener {

    static final String OBJECTIVE = "gamecore_sidebar";
    // Score holder names of the lines. They are never shown: every line has a custom name.
    static final String ENTRY_PREFIX = "gamecore-line-";

    private final Plugin plugin;
    private final SidebarSettings settings;
    private final ClaimIndex claims;
    private final SidebarSessions sessions;
    // Main thread only. The scoreboard each player was given on this login.
    private final Map<UUID, Scoreboard> boards = new HashMap<>();
    private boolean foreignScoreboardLogged;
    private BukkitTask task;

    public BalanceSidebar(Plugin plugin, SidebarSettings settings, WalletService wallets, ClaimIndex claims) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.claims = Objects.requireNonNull(claims, "claims");
        Objects.requireNonNull(wallets, "wallets");
        this.sessions = new SidebarSessions(wallets::wallet,
                runnable -> plugin.getServer().getScheduler().runTask(plugin, runnable),
                (player, balance) -> render(player),
                (player, failure) -> plugin.getLogger().log(Level.WARNING,
                        "The sidebar could not read the wallet of " + player + "; it shows - until a read works", failure));
    }

    /** Registers the listener and the refresh timer, and shows the sidebar to players already online. */
    public void start() {
        if (!settings.enabled()) {
            plugin.getLogger().info("The sidebar is off (" + SidebarSettings.ENABLED_KEY + ": false)");
            return;
        }
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::refreshAll,
                settings.refreshTicks(), settings.refreshTicks());
        plugin.getServer().getOnlinePlayers().forEach(this::attach);
    }

    /** Main thread. Stops refreshing and gives every player who still shows a sidebar the main scoreboard back. */
    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        Scoreboard main = plugin.getServer().getScoreboardManager().getMainScoreboard();
        for (Map.Entry<UUID, Scoreboard> entry : boards.entrySet()) {
            Player player = plugin.getServer().getPlayer(entry.getKey());
            if (player != null && player.getScoreboard() == entry.getValue()) {
                player.setScoreboard(main);
            }
            sessions.close(entry.getKey());
        }
        boards.clear();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        attach(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        boards.remove(id);
        sessions.close(id);
    }

    private void attach(Player player) {
        Scoreboard main = plugin.getServer().getScoreboardManager().getMainScoreboard();
        if (player.getScoreboard() != main) {
            // Another plugin gave this player a scoreboard of its own; replacing it would break that plugin.
            if (!foreignScoreboardLogged) {
                foreignScoreboardLogged = true;
                plugin.getLogger().info("Another plugin set the scoreboard of " + player.getName()
                        + ", so GameCore shows no sidebar to players who already have one");
            }
            return;
        }
        Scoreboard board = plugin.getServer().getScoreboardManager().getNewScoreboard();
        Objective objective = board.registerNewObjective(OBJECTIVE, Criteria.DUMMY, settings.title());
        objective.numberFormat(NumberFormat.blank());
        objective.setDisplaySlot(DisplaySlot.SIDEBAR);
        player.setScoreboard(board);
        UUID id = player.getUniqueId();
        boards.put(id, board);
        sessions.open(id);
        render(id);
        sessions.refresh(id);
    }

    private void refreshAll() {
        for (UUID id : new ArrayList<>(boards.keySet())) {
            if (render(id)) {
                sessions.refresh(id);
            }
        }
    }

    // Writes the lines again. False, and the sidebar forgotten, when the player left or another
    // plugin replaced the scoreboard.
    private boolean render(UUID id) {
        Scoreboard board = boards.get(id);
        Player player = plugin.getServer().getPlayer(id);
        if (board == null || player == null || player.getScoreboard() != board) {
            boards.remove(id);
            sessions.close(id);
            return false;
        }
        Objective objective = board.getObjective(OBJECTIVE);
        if (objective == null) {
            boards.remove(id);
            sessions.close(id);
            return false;
        }
        long now = System.currentTimeMillis();
        Optional<Money> balance = sessions.balance(id);
        write(objective, SidebarLines.lines(settings, balance,
                SidebarLines.ClaimSummary.of(claims.ofOwner(id), now), now));
        return true;
    }

    // The highest score is the top line, so line i gets size - i.
    private static void write(Objective objective, List<Component> lines) {
        for (int i = 0; i < lines.size(); i++) {
            Score score = objective.getScore(ENTRY_PREFIX + i);
            // Only what changed is set, so an unchanged sidebar sends the player nothing.
            if (!score.isScoreSet() || score.getScore() != lines.size() - i) {
                score.setScore(lines.size() - i);
            }
            if (!lines.get(i).equals(score.customName())) {
                score.customName(lines.get(i));
            }
        }
    }
}
