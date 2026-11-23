package com.ourserver.gamecore.travel;

import java.time.Duration;
import java.util.function.Function;

/**
 * Validated {@code home} settings from {@code config.yml}; a missing key has its default.
 *
 * @param cooldown time between two uses of {@code /home} by one player
 * @param combat   a player hit by another player within this time cannot use {@code /home}
 * @param maxHomes how many numbered homes each player may save
 */
public record HomeSettings(Duration cooldown, Duration combat, int maxHomes) {

    public static final String COOLDOWN_KEY = "home.cooldown-seconds";
    public static final String COMBAT_KEY = "home.combat-seconds";
    public static final String MAX_HOMES_KEY = "home.max-homes";
    static final int MAX_HOMES_LIMIT = 20;

    public HomeSettings {
        if (cooldown.isNegative() || combat.isNegative()) {
            throw new IllegalArgumentException("home cooldown and combat time cannot be negative");
        }
        if (maxHomes < 1 || maxHomes > MAX_HOMES_LIMIT) {
            throw new IllegalArgumentException(MAX_HOMES_KEY + " must be between 1 and " + MAX_HOMES_LIMIT
                    + ", got: " + maxHomes);
        }
    }

    public static HomeSettings parse(Function<String, Object> config) {
        return new HomeSettings(Duration.ofSeconds(whole(config, COOLDOWN_KEY, 60, 0, 86_400)),
                Duration.ofSeconds(whole(config, COMBAT_KEY, 15, 0, 3_600)),
                (int) whole(config, MAX_HOMES_KEY, 4, 1, MAX_HOMES_LIMIT));
    }

    private static long whole(Function<String, Object> config, String key, long fallback, long min, long max) {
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
        return number;
    }
}
