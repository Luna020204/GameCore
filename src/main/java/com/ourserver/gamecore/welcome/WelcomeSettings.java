package com.ourserver.gamecore.welcome;

import java.util.Objects;
import java.util.function.Function;

/**
 * Validated {@code welcome} settings from {@code config.yml}; a missing key has its default.
 *
 * @param enabled           whether players joining for the first time get the chat welcome (it then
 *                          replaces the first-join /guide hint, so nobody is welcomed twice)
 * @param lineIntervalTicks server ticks between two lines of the welcome, 1 to {@value #MAX_INTERVAL_TICKS}
 * @param serverName        {@code server-name}, shown in capitals; blank shows just "WELCOME"
 */
public record WelcomeSettings(boolean enabled, long lineIntervalTicks, String serverName) {

    public static final String ENABLED_KEY = "welcome.enabled";
    public static final String INTERVAL_KEY = "welcome.line-interval-ticks";
    public static final String SERVER_NAME_KEY = "server-name";

    static final long DEFAULT_INTERVAL_TICKS = 8;
    static final long MAX_INTERVAL_TICKS = 20;
    static final String DEFAULT_SERVER_NAME = "SlabByte";

    public WelcomeSettings {
        Objects.requireNonNull(serverName, "serverName");
        if (lineIntervalTicks < 1 || lineIntervalTicks > MAX_INTERVAL_TICKS) {
            throw new IllegalArgumentException(INTERVAL_KEY + " must be between 1 and " + MAX_INTERVAL_TICKS
                    + " ticks, got: " + lineIntervalTicks);
        }
    }

    /** @param config reads a key, with the bundled config.yml as defaults ({@code getConfig()::get}) */
    public static WelcomeSettings parse(Function<String, Object> config) {
        Object enabled = config.apply(ENABLED_KEY);
        if (enabled != null && !(enabled instanceof Boolean)) {
            throw new IllegalArgumentException(ENABLED_KEY + " must be true or false, got: \"" + enabled + "\"");
        }
        Object interval = config.apply(INTERVAL_KEY);
        if (interval != null && !(interval instanceof Integer || interval instanceof Long)) {
            throw new IllegalArgumentException(INTERVAL_KEY + " must be a whole number, got: \"" + interval + "\"");
        }
        Object name = config.apply(SERVER_NAME_KEY);
        return new WelcomeSettings(
                enabled == null || (Boolean) enabled,
                interval == null ? DEFAULT_INTERVAL_TICKS : ((Number) interval).longValue(),
                name == null ? DEFAULT_SERVER_NAME : name.toString());
    }
}
