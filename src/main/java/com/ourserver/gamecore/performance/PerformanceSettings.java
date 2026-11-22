package com.ourserver.gamecore.performance;

/**
 * Validated {@code performance} settings from {@code config.yml}.
 *
 * @param stallMillis a tick at least this long is logged as a main-thread stall
 */
public record PerformanceSettings(long stallMillis) {

    public static final String STALL_KEY = "performance.stall-ms";
    static final long DEFAULT_STALL_MILLIS = 1000;
    static final long MIN_STALL_MILLIS = 100;
    static final long MAX_STALL_MILLIS = 60_000;

    public PerformanceSettings {
        if (stallMillis < MIN_STALL_MILLIS || stallMillis > MAX_STALL_MILLIS) {
            throw new IllegalArgumentException(STALL_KEY + " must be between " + MIN_STALL_MILLIS + " and "
                    + MAX_STALL_MILLIS + " ms, got: " + stallMillis);
        }
    }

    /**
     * @param stall value of {@value #STALL_KEY}: whole milliseconds, 100 to 60000; missing means 1000,
     *              so a config.yml written before this setting existed still starts
     * @throws IllegalArgumentException if the value is not a whole number or out of range
     */
    public static PerformanceSettings parse(Object stall) {
        if (stall == null) {
            return new PerformanceSettings(DEFAULT_STALL_MILLIS);
        }
        if (!(stall instanceof Integer || stall instanceof Long)) {
            throw new IllegalArgumentException(STALL_KEY + " must be a whole number of milliseconds, got: \""
                    + stall + "\" (" + stall.getClass().getSimpleName() + ")");
        }
        return new PerformanceSettings(((Number) stall).longValue());
    }
}
