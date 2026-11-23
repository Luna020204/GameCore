package com.ourserver.gamecore.claims;

import java.util.function.Function;

/**
 * Validated {@code claims.border} settings from {@code config.yml} for {@code /claim border on}
 * (MS-107). Every key may be missing (an older config file), and then has its default.
 *
 * @param periodTicks ticks between two drawings of the edges; a particle fades in about a second,
 *                    so more than 20 makes the edges blink
 * @param radius      blocks around the player within which claims are outlined
 */
public record ClaimBorderSettings(int periodTicks, int radius) {

    public static final String PERIOD_KEY = "claims.border.period-ticks";
    public static final String RADIUS_KEY = "claims.border.radius";
    static final int DEFAULT_PERIOD_TICKS = 10;
    static final int DEFAULT_RADIUS = 48;
    static final int MIN_PERIOD_TICKS = 5;
    static final int MAX_PERIOD_TICKS = 100;
    static final int MIN_RADIUS = 8;

    public ClaimBorderSettings {
        if (periodTicks < MIN_PERIOD_TICKS || periodTicks > MAX_PERIOD_TICKS) {
            throw new IllegalArgumentException(PERIOD_KEY + " must be between " + MIN_PERIOD_TICKS + " and "
                    + MAX_PERIOD_TICKS + ", got: " + periodTicks);
        }
        if (radius < MIN_RADIUS || radius > ClaimOutline.VIEW_RADIUS) {
            throw new IllegalArgumentException(RADIUS_KEY + " must be between " + MIN_RADIUS + " and "
                    + ClaimOutline.VIEW_RADIUS + ", got: " + radius);
        }
    }

    public static ClaimBorderSettings defaults() {
        return new ClaimBorderSettings(DEFAULT_PERIOD_TICKS, DEFAULT_RADIUS);
    }

    public static ClaimBorderSettings parse(Function<String, Object> config) {
        return new ClaimBorderSettings(whole(config, PERIOD_KEY, DEFAULT_PERIOD_TICKS),
                whole(config, RADIUS_KEY, DEFAULT_RADIUS));
    }

    // Range checks are left to the constructor so each key has one message.
    private static int whole(Function<String, Object> config, String key, int fallback) {
        Object value = config.apply(key);
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(key + " must be a whole number, got: \"" + value + "\"");
        }
        long number = ((Number) value).longValue();
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(key + " is out of range: " + number);
        }
        return (int) number;
    }
}
