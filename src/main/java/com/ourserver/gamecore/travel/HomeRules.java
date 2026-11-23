package com.ourserver.gamecore.travel;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** The {@code /home} cooldown and combat block, without a server. Times are epoch milliseconds. */
final class HomeRules {

    private final HomeSettings settings;
    private final CombatTags combat;
    private final Map<UUID, Long> lastUse = new ConcurrentHashMap<>();

    HomeRules(HomeSettings settings, CombatTags combat) {
        this.settings = settings;
        this.combat = combat;
    }

    /** What still blocks {@code /home} now, or empty if the player may go. */
    Optional<String> blocked(UUID player, long now) {
        return blocked(player, now, "/home");
    }

    /** The same check for {@code command}, which shares the cooldown with {@code /home}. */
    Optional<String> blocked(UUID player, long now, String command) {
        var fighting = combat.secondsLeft(player, now, settings.combat());
        if (fighting.isPresent()) {
            return Optional.of("You were hit by a player. Wait " + fighting.getAsLong() + " s before using " + command + ".");
        }
        Long used = lastUse.get(player);
        if (used != null && now - used < settings.cooldown().toMillis()) {
            long seconds = (settings.cooldown().toMillis() - (now - used) + 999) / 1000;
            return Optional.of("You can use " + command + " again in " + seconds + " s.");
        }
        return Optional.empty();
    }

    void used(UUID player, long now) {
        lastUse.put(player, now);
    }
}
