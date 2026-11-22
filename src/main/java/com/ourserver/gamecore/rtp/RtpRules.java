package com.ourserver.gamecore.rtp;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.random.RandomGenerator;

/**
 * The parts of {@code /rtp} that need no server: where to try, which blocks are safe to stand on,
 * and the per-player cooldown and combat tag. Times are epoch milliseconds.
 */
final class RtpRules {

    /** Ground that would hurt, sink or drop a player who lands on it. */
    static final Set<String> UNSAFE_GROUND = Set.of("WATER", "LAVA", "MAGMA_BLOCK", "CACTUS", "CAMPFIRE",
            "SOUL_CAMPFIRE", "FIRE", "SOUL_FIRE", "POWDER_SNOW", "SWEET_BERRY_BUSH", "WITHER_ROSE",
            "POINTED_DRIPSTONE", "BUBBLE_COLUMN", "KELP", "KELP_PLANT", "SEAGRASS", "TALL_SEAGRASS", "ICE");
    /** Distance from an active claim that a landing spot keeps. */
    static final int CLAIM_MARGIN = 8;
    static final int ATTEMPTS = 12;

    private final RtpSettings settings;
    private final Map<UUID, Long> lastUse = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastHit = new ConcurrentHashMap<>();

    RtpRules(RtpSettings settings) {
        this.settings = settings;
    }

    /** A point in the ring between the two radii around the spawn, evenly spread over its area. */
    static int[] pick(RtpSettings settings, int spawnX, int spawnZ, RandomGenerator random) {
        double min = settings.minRadius();
        double max = settings.maxRadius();
        double radius = Math.sqrt(min * min + random.nextDouble() * (max * max - min * min));
        double angle = random.nextDouble() * 2 * Math.PI;
        return new int[]{spawnX + (int) Math.floor(radius * Math.cos(angle)),
                spawnZ + (int) Math.floor(radius * Math.sin(angle))};
    }

    /** Whether a player can stand on {@code ground} with two free blocks above it. */
    static boolean safe(String ground, boolean groundSolid, boolean feetPassable, boolean headPassable) {
        return groundSolid && !UNSAFE_GROUND.contains(ground) && !ground.endsWith("LEAVES")
                && feetPassable && headPassable;
    }

    /** What still blocks a teleport now, or empty if the player may go. */
    Optional<String> blocked(UUID player, long now) {
        Long hit = lastHit.get(player);
        if (hit != null && now - hit < settings.combat().toMillis()) {
            long seconds = Math.max(1, (settings.combat().toMillis() - (now - hit) + 999) / 1000);
            return Optional.of("You were hit by a player. Wait " + seconds + " s before using /rtp.");
        }
        Long used = lastUse.get(player);
        if (used != null && now - used < settings.cooldown().toMillis()) {
            long seconds = (settings.cooldown().toMillis() - (now - used) + 999) / 1000;
            return Optional.of("You can use /rtp again in " + format(seconds) + ".");
        }
        return Optional.empty();
    }

    void used(UUID player, long now) {
        lastUse.put(player, now);
    }

    void hit(UUID player, long now) {
        lastHit.put(player, now);
    }

    static String format(long seconds) {
        return seconds >= 60 ? (seconds / 60) + " min " + (seconds % 60) + " s" : seconds + " s";
    }
}
