package com.ourserver.gamecore.travel;

import java.time.Duration;
import java.util.function.Function;

/**
 * Validated {@code home} settings from {@code config.yml}; a missing key has its default.
 *
 * @param cooldown time between two uses of {@code /home} by one player
 * @param combat   a player hit by another player within this time cannot use {@code /home}
 */
public record HomeSettings(Duration cooldown, Duration combat) {

    public static final String COOLDOWN_KEY = "home.cooldown-seconds";
    public static final String COMBAT_KEY = "home.combat-seconds";

    public HomeSettings {
        if (cooldown.isNegative() || combat.isNegative()) {
            throw new IllegalArgumentException("home cooldown and combat time cannot be negative");
        }
    }

    public static HomeSettings parse(Function<String, Object> config) {
        return new HomeSettings(Duration.ofSeconds(seconds(config, COOLDOWN_KEY, 60, 86_400)),
                Duration.ofSeconds(seconds(config, COMBAT_KEY, 15, 3_600)));
    }

    private static long seconds(Function<String, Object> config, String key, long fallback, long max) {
        Object value = config.apply(key);
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(key + " must be a whole number, got: \"" + value + "\"");
        }
        long number = ((Number) value).longValue();
        if (number < 0 || number > max) {
            throw new IllegalArgumentException(key + " must be between 0 and " + max + ", got: " + number);
        }
        return number;
    }
}
