package com.ourserver.gamecore.identity;

import java.time.Duration;
import java.util.Objects;

/**
 * Validated identity settings from {@code config.yml}.
 *
 * @param loginTimeout how long a joining player waits for their account before being refused
 */
public record IdentitySettings(Duration loginTimeout) {

    public static final String LOGIN_TIMEOUT_KEY = "identity.login-timeout-seconds";
    static final long MAX_LOGIN_TIMEOUT_SECONDS = 30;

    public IdentitySettings {
        Objects.requireNonNull(loginTimeout, "loginTimeout");
        if (loginTimeout.isNegative() || loginTimeout.isZero()) {
            throw new IllegalArgumentException("loginTimeout must be positive, got: " + loginTimeout);
        }
    }

    /**
     * Builds settings from raw config values.
     *
     * @param loginTimeout value of {@value #LOGIN_TIMEOUT_KEY}: whole seconds, 1 to 30
     * @throws IllegalArgumentException if the value is missing, not a whole number, or out of range
     */
    public static IdentitySettings parse(Object loginTimeout) {
        // Only whole numbers. YAML gives Integer or Long for those; 1.5, "5" or true are rejected.
        if (!(loginTimeout instanceof Integer || loginTimeout instanceof Long)) {
            throw new IllegalArgumentException(LOGIN_TIMEOUT_KEY + " must be a whole number of seconds, got: "
                    + (loginTimeout == null ? "nothing (the key is missing)"
                    : "\"" + loginTimeout + "\" (" + loginTimeout.getClass().getSimpleName() + ")"));
        }
        long seconds = ((Number) loginTimeout).longValue();
        if (seconds < 1 || seconds > MAX_LOGIN_TIMEOUT_SECONDS) {
            throw new IllegalArgumentException(LOGIN_TIMEOUT_KEY + " must be between 1 and "
                    + MAX_LOGIN_TIMEOUT_SECONDS + " seconds, got: " + seconds);
        }
        return new IdentitySettings(Duration.ofSeconds(seconds));
    }
}
