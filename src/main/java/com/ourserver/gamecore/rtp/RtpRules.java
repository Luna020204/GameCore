package com.ourserver.gamecore.rtp;

import com.ourserver.gamecore.travel.CombatTags;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.random.RandomGenerator;

/**
 * The parts of {@code /rtp} that need no server: where to try, which blocks are safe to stand on,
 * the farthest it may go inside the world border, and the per-player cooldown and combat tag. Times are epoch milliseconds.
 */
final class RtpRules {

    /** Ground that would hurt, sink or drop a player who lands on it. */
    static final Set<String> UNSAFE_GROUND = Set.of("WATER", "LAVA", "MAGMA_BLOCK", "CACTUS", "CAMPFIRE",
            "SOUL_CAMPFIRE", "FIRE", "SOUL_FIRE", "POWDER_SNOW", "SWEET_BERRY_BUSH", "WITHER_ROSE",
            "POINTED_DRIPSTONE", "BUBBLE_COLUMN", "KELP", "KELP_PLANT", "SEAGRASS", "TALL_SEAGRASS", "ICE");
    /** Distance from an active claim that a landing spot keeps. */
    static final int CLAIM_MARGIN = 8;
    static final int ATTEMPTS = 12;
    /** Blocks a landing spot keeps from the world border. */
    static final int BORDER_MARGIN = 32;

    private final RtpSettings settings;
    private final CombatTags combat;
    private final Map<UUID, Long> lastUse = new ConcurrentHashMap<>();

    RtpRules(RtpSettings settings, CombatTags combat) {
        this.settings = settings;
        this.combat = combat;
    }

    /** A point in the ring between the two radii around the spawn, evenly spread over its area. */
    static int[] pick(RtpSettings settings, int spawnX, int spawnZ, RandomGenerator random) {
        return pick(settings.minRadius(), settings.maxRadius(), spawnX, spawnZ, random);
    }

    /** The same, between {@code min} and {@code max} blocks. */
    static int[] pick(double min, double max, int spawnX, int spawnZ, RandomGenerator random) {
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
        var fighting = combat.secondsLeft(player, now, settings.combat());
        if (fighting.isPresent()) {
            return Optional.of("You were hit by a player. Wait " + fighting.getAsLong() + " s before using /rtp.");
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

    /**
     * The farthest /rtp goes from the spawn inside a square border of {@code borderSize} blocks
     * centred on it, keeping {@link #BORDER_MARGIN} blocks from the edge; never above the configured
     * maximum.
     */
    static int effectiveMax(RtpSettings settings, double borderSize) {
        long fromBorder = (long) Math.floor(borderSize / 2) - BORDER_MARGIN;
        return (int) Math.max(0, Math.min(settings.maxRadius(), fromBorder));
    }

    static String format(long seconds) {
        return seconds >= 60 ? (seconds / 60) + " min " + (seconds % 60) + " s" : seconds + " s";
    }
}
