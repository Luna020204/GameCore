package com.ourserver.gamecore.rtp;

import java.time.Duration;
import java.util.function.Function;

/**
 * Validated {@code rtp} settings from {@code config.yml}. Every key may be missing (an older config
 * file), and then has its default.
 *
 * @param minRadius blocks from the world spawn, at least
 * @param maxRadius blocks from the world spawn, at most
 * @param cooldown  time between two random teleports of one player
 * @param combat    a player hit by another player within this time cannot teleport (GDD 2.2: PvP)
 */
public record RtpSettings(int minRadius, int maxRadius, Duration cooldown, Duration combat) {

    public static final String MIN_RADIUS_KEY = "rtp.min-radius";
    public static final String MAX_RADIUS_KEY = "rtp.max-radius";
    public static final String COOLDOWN_KEY = "rtp.cooldown-seconds";
    public static final String COMBAT_KEY = "rtp.combat-seconds";
    static final int MAX_RADIUS_LIMIT = 29_000_000;

    public RtpSettings {
        if (minRadius < 0 || maxRadius <= minRadius || maxRadius > MAX_RADIUS_LIMIT) {
            throw new IllegalArgumentException("rtp radius must satisfy 0 <= min-radius < max-radius <= "
                    + MAX_RADIUS_LIMIT + ", got " + minRadius + ".." + maxRadius);
        }
        if (cooldown.isNegative() || combat.isNegative()) {
            throw new IllegalArgumentException("rtp cooldown and combat time cannot be negative");
        }
    }

    public static RtpSettings parse(Function<String, Object> config) {
        return new RtpSettings(whole(config, MIN_RADIUS_KEY, 1000, 0, MAX_RADIUS_LIMIT),
                whole(config, MAX_RADIUS_KEY, 5000, 1, MAX_RADIUS_LIMIT),
                Duration.ofSeconds(whole(config, COOLDOWN_KEY, 600, 0, 86_400)),
                Duration.ofSeconds(whole(config, COMBAT_KEY, 15, 0, 3_600)));
    }

    private static int whole(Function<String, Object> config, String key, int fallback, int min, int max) {
        Object value = config.apply(key);
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(key + " must be a whole number, got: \"" + value + "\"");
        }
        long number = ((Number) value).longValue();
        if (number < min || number > max) {
            throw new IllegalArgumentException(key + " must be between " + min + " and " + max + ", got: " + number);
        }
        return (int) number;
    }
}
