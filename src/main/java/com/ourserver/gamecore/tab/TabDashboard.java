package com.ourserver.gamecore.tab;

import com.ourserver.gamecore.claims.ActiveClaim;
import com.ourserver.gamecore.claims.ClaimIndex;
import com.ourserver.gamecore.economy.WalletService;
import net.kyori.adventure.text.Component;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;

/**
 * The SlabByte TAB dashboard: a header with the logo and a footer with the viewer's own profile
 * (name, balance, claims) and the server (online, their ping, their world). It uses only the player
 * list header and footer: the list of players, their skins, names and pings, scoreboards, teams and
 * the sidebar are left alone. Main thread; players are kept by UUID only.
 *
 * <p>With {@code tab.enabled: false} nothing is registered and no header or footer is ever sent.
 */
public final class TabDashboard implements Listener {

    private final Plugin plugin;
    private final TabSettings settings;
    private final TabBoard board;
    private BukkitTask task;

    public TabDashboard(Plugin plugin, TabSettings settings, WalletService wallets, ClaimIndex claims) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.settings = Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(wallets, "wallets");
        Objects.requireNonNull(claims, "claims");
        Server server = plugin.getServer();
        this.board = board(plugin, server, wallets, claims);
    }

    TabDashboard(Plugin plugin, TabSettings settings, TabBoard board) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.board = Objects.requireNonNull(board, "board");
    }

    private static TabBoard board(Plugin plugin, Server server, WalletService wallets, ClaimIndex claims) {
        return new TabBoard(wallets::wallet,
                runnable -> server.getScheduler().runTask(plugin, runnable),
                (player, failure) -> plugin.getLogger().log(Level.WARNING,
                        "The TAB dashboard could not read the wallet of " + player + "; it shows - until a read works",
                        failure),
                id -> Optional.ofNullable(server.getPlayer(id)).filter(Player::isOnline).map(TabDashboard::viewer),
                id -> activeClaims(claims.ofOwner(id), System.currentTimeMillis()),
                () -> server.getOnlinePlayers().size(),
                server::getMaxPlayers);
    }

    static int activeClaims(List<ActiveClaim> owned, long now) {
        int active = 0;
        for (ActiveClaim claim : owned) {
            if (claim.claim().isActiveAt(now)) {
                active++;
            }
        }
        return active;
    }

    private static TabBoard.Viewer viewer(Player player) {
        return new TabBoard.Viewer() {
            @Override
            public String name() {
                return player.getName();
            }

            @Override
            public int pingMillis() {
                return player.getPing();
            }

            @Override
            public String world() {
                World world = player.getWorld();
                List<World> worlds = player.getServer().getWorlds();
                return TabLayout.worldLabel(!worlds.isEmpty() && worlds.getFirst().equals(world),
                        world.getEnvironment(), world.getName());
            }

            @Override
            public void show(Component header, Component footer) {
                player.sendPlayerListHeaderAndFooter(header, footer);
            }
        };
    }

    /**
     * Registers the listener and the refresh timer and shows the dashboard to players already online.
     *
     * @return false, having touched nothing, when {@code tab.enabled} is false
     */
    public boolean start() {
        if (!settings.enabled()) {
            plugin.getLogger().info("The TAB dashboard is off (" + TabSettings.ENABLED_KEY + ": false)");
            return false;
        }
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, board::refreshAll,
                settings.refreshIntervalTicks(), settings.refreshIntervalTicks());
        plugin.getServer().getOnlinePlayers().forEach(player -> board.open(player.getUniqueId()));
        return true;
    }

    /** Main thread. Stops refreshing and clears the header and footer this dashboard sent. */
    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        for (UUID id : board.open()) {
            Player player = plugin.getServer().getPlayer(id);
            if (player != null && player.isOnline()) {
                player.sendPlayerListHeaderAndFooter(Component.empty(), Component.empty());
            }
            board.close(id);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        board.open(event.getPlayer().getUniqueId());
        board.renderAll(); // everyone's online count
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        board.close(event.getPlayer().getUniqueId());
        // The leaving player still counts as online during this event; count again on the next tick.
        if (plugin.isEnabled()) {
            plugin.getServer().getScheduler().runTask(plugin, board::renderAll);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        board.render(event.getPlayer().getUniqueId());
    }
}
