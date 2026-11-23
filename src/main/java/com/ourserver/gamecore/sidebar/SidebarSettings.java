package com.ourserver.gamecore.sidebar;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;

import java.time.Duration;
import java.util.Objects;
import java.util.function.Function;

/**
 * Validated {@code sidebar} settings from {@code config.yml} (MS-108); a missing key has its default.
 *
 * @param enabled         whether players get the sidebar at all
 * @param refresh         time between two refreshes of every shown sidebar
 * @param title           the line above the sidebar (MiniMessage in the config)
 * @param footer          the last line; {@link Component#empty()} leaves it out
 * @param showBalance     the {@code Balance} line
 * @param showClaims      the {@code Claims} line: active claims the player owns
 * @param showClaimExpiry the {@code Expires} line: time until the player's first active claim expires
 */
public record SidebarSettings(boolean enabled, Duration refresh, Component title, Component footer,
                              boolean showBalance, boolean showClaims, boolean showClaimExpiry) {

    public static final String ENABLED_KEY = "sidebar.enabled";
    public static final String REFRESH_KEY = "sidebar.refresh-seconds";
    public static final String TITLE_KEY = "sidebar.title";
    public static final String FOOTER_KEY = "sidebar.footer";
    public static final String SHOW_BALANCE_KEY = "sidebar.show.balance";
    public static final String SHOW_CLAIMS_KEY = "sidebar.show.claims";
    public static final String SHOW_CLAIM_EXPIRY_KEY = "sidebar.show.claim-expiry";

    static final long DEFAULT_REFRESH_SECONDS = 4;
    static final long MIN_REFRESH_SECONDS = 1;
    static final long MAX_REFRESH_SECONDS = 60;
    static final String DEFAULT_TITLE = "<gold><bold>BONEMEAL";
    static final String DEFAULT_FOOTER = "<gray>SURVIVAL SMP";
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    public SidebarSettings {
        Objects.requireNonNull(refresh, "refresh");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(footer, "footer");
        if (refresh.compareTo(Duration.ofSeconds(MIN_REFRESH_SECONDS)) < 0
                || refresh.compareTo(Duration.ofSeconds(MAX_REFRESH_SECONDS)) > 0) {
            throw new IllegalArgumentException(REFRESH_KEY + " must be between " + MIN_REFRESH_SECONDS + " and "
                    + MAX_REFRESH_SECONDS + " seconds, got: " + refresh.toSeconds());
        }
    }

    public static SidebarSettings parse(Function<String, Object> config) {
        return new SidebarSettings(
                bool(config, ENABLED_KEY, true),
                Duration.ofSeconds(whole(config, REFRESH_KEY, DEFAULT_REFRESH_SECONDS)),
                MINI_MESSAGE.deserialize(text(config, TITLE_KEY, DEFAULT_TITLE)),
                MINI_MESSAGE.deserialize(text(config, FOOTER_KEY, DEFAULT_FOOTER)),
                bool(config, SHOW_BALANCE_KEY, true),
                bool(config, SHOW_CLAIMS_KEY, true),
                bool(config, SHOW_CLAIM_EXPIRY_KEY, false));
    }

    /** The refresh period in server ticks (20 per second). */
    long refreshTicks() {
        return refresh.toSeconds() * 20L;
    }

    private static boolean bool(Function<String, Object> config, String key, boolean fallback) {
        Object value = config.apply(key);
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof Boolean flag)) {
            throw new IllegalArgumentException(key + " must be true or false, got: \"" + value + "\"");
        }
        return flag;
    }

    private static long whole(Function<String, Object> config, String key, long fallback) {
        Object value = config.apply(key);
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(key + " must be a whole number, got: \"" + value + "\"");
        }
        long number = ((Number) value).longValue();
        if (number < MIN_REFRESH_SECONDS || number > MAX_REFRESH_SECONDS) {
            throw new IllegalArgumentException(key + " must be between " + MIN_REFRESH_SECONDS + " and "
                    + MAX_REFRESH_SECONDS + ", got: " + number);
        }
        return number;
    }

    private static String text(Function<String, Object> config, String key, String fallback) {
        Object value = config.apply(key);
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof String string)) {
            throw new IllegalArgumentException(key + " must be text, got: \"" + value + "\"");
        }
        return string;
    }
}
