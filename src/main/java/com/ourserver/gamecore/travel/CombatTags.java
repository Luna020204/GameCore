package com.ourserver.gamecore.travel;

import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;

import java.time.Duration;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * When each player last hit or was hit by another player (GDD 2.2 PvP), so travel commands
 * ({@code /rtp}, {@code /home}) cannot be used to escape a fight. Times are epoch milliseconds.
 */
public final class CombatTags implements Listener {

    private final Map<UUID, Long> lastHit = new ConcurrentHashMap<>();

    public void hit(UUID player, long now) {
        lastHit.put(player, now);
    }

    /** Whole seconds until {@code player} may travel again, or empty if they may now. */
    public OptionalLong secondsLeft(UUID player, long now, Duration combat) {
        Long hit = lastHit.get(player);
        if (hit == null || now - hit >= combat.toMillis()) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(Math.max(1, (combat.toMillis() - (now - hit) + 999) / 1000));
    }

    // Direct hits and projectiles both count, for the victim and for the attacker.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) {
            return;
        }
        Player attacker = event.getDamager() instanceof Player direct ? direct
                : event.getDamager() instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter
                ? shooter : null;
        if (attacker == null || attacker.equals(victim)) {
            return;
        }
        long now = System.currentTimeMillis();
        hit(victim.getUniqueId(), now);
        hit(attacker.getUniqueId(), now);
    }
}
