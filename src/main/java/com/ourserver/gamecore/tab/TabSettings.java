package com.ourserver.gamecore.tab;

import java.util.function.Function;

/**
 * Validated {@code tab} settings from {@code config.yml}; a missing key has its default.
 *
 * @param enabled              whether GameCore writes the player list header and footer at all
 * @param refreshIntervalTicks server ticks between two refreshes of every player's footer,
 *                             {@value #MIN_INTERVAL_TICKS} to {@value #MAX_INTERVAL_TICKS}
 */
public record TabSettings(boolean enabled, long refreshIntervalTicks) {

    public static final String ENABLED_KEY = "tab.enabled";
    public static final String INTERVAL_KEY = "tab.refresh-interval-ticks";

    static final long DEFAULT_INTERVAL_TICKS = 80;
    static final long MIN_INTERVAL_TICKS = 20;
    static final long MAX_INTERVAL_TICKS = 1200;

    public TabSettings {
        if (refreshIntervalTicks < MIN_INTERVAL_TICKS || refreshIntervalTicks > MAX_INTERVAL_TICKS) {
            throw new IllegalArgumentException(INTERVAL_KEY + " must be between " + MIN_INTERVAL_TICKS + " and "
                    + MAX_INTERVAL_TICKS + " ticks, got: " + refreshIntervalTicks);
        }
    }

    /** @param config reads a key, with the bundled config.yml as defaults ({@code getConfig()::get}) */
    public static TabSettings parse(Function<String, Object> config) {
        Object enabled = config.apply(ENABLED_KEY);
        if (enabled != null && !(enabled instanceof Boolean)) {
            throw new IllegalArgumentException(ENABLED_KEY + " must be true or false, got: \"" + enabled + "\"");
        }
        Object interval = config.apply(INTERVAL_KEY);
        if (interval != null && !(interval instanceof Integer || interval instanceof Long)) {
            throw new IllegalArgumentException(INTERVAL_KEY + " must be a whole number of ticks, got: \"" + interval + "\"");
        }
        return new TabSettings(enabled == null || (Boolean) enabled,
                interval == null ? DEFAULT_INTERVAL_TICKS : ((Number) interval).longValue());
    }
}
