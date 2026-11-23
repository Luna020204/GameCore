package com.ourserver.gamecore.claims;

import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Warns owners that a claim expires within 24 hours (GC-106, GDD 2.5): when they join, and every few
 * minutes while they are online. Each claim and expiry time is warned about once per server run, so
 * renewing it (a new expiry) can warn again later. Reads only the in-memory {@link ClaimIndex}.
 */
public final class ClaimExpiryNotifier implements Listener {

    static final long CHECK_TICKS = 5L * 60L * 20L;
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final ClaimIndex index;
    private final Plugin plugin;
    private final Set<String> warned = ConcurrentHashMap.newKeySet();
    private BukkitTask task;

    public ClaimExpiryNotifier(ClaimIndex index, Plugin plugin) {
        this.index = Objects.requireNonNull(index, "index");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    public void start() {
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::checkAll, CHECK_TICKS, CHECK_TICKS);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        check(event.getPlayer());
    }

    private void checkAll() {
        plugin.getServer().getOnlinePlayers().forEach(this::check);
    }

    private void check(Player player) {
        long now = System.currentTimeMillis();
        for (ActiveClaim active : index.ofOwner(player.getUniqueId())) {
            Claim claim = active.claim();
            if (ClaimService.needsExpiryWarning(claim, now) && warned.add(claim.claimId() + "@" + claim.expiresAt())) {
                ClaimArea area = claim.area();
                player.sendMessage(MINI_MESSAGE.deserialize(
                        "<gold>Your claim at <x>, <z> expires in <left>.</gold> <gray>Stand in it and use /claim renew"
                                + " to keep it. When it expires, anyone may loot it.",
                        TagResolver.resolver(
                                Placeholder.unparsed("x", Integer.toString(area.minX())),
                                Placeholder.unparsed("z", Integer.toString(area.minZ())),
                                Placeholder.unparsed("left", timeLeft(claim.expiresAt() - now)))));
            }
        }
    }

    /** {@code 23 hours}, {@code 45 minutes}, or {@code less than a minute}. Also used by the sidebar (MS-108). */
    public static String timeLeft(long millis) {
        Duration left = Duration.ofMillis(Math.max(0, millis));
        if (left.toHours() >= 1) {
            return left.toHours() + (left.toHours() == 1 ? " hour" : " hours");
        }
        if (left.toMinutes() >= 1) {
            return left.toMinutes() + (left.toMinutes() == 1 ? " minute" : " minutes");
        }
        return "less than a minute";
    }
}
