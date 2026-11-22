package com.ourserver.gamecore.database;

/**
 * Scheduled database backups from {@code config.yml}.
 *
 * @param intervalMinutes minutes between scheduled copies; 0 turns them off
 * @param keep            scheduled copies kept; older ones are deleted
 */
public record BackupSettings(int intervalMinutes, int keep) {

    static final String INTERVAL_KEY = "database.backup.interval-minutes";
    static final String KEEP_KEY = "database.backup.keep";
    static final int MAX_INTERVAL_MINUTES = 1440;
    static final int MAX_KEEP = 1000;

    public BackupSettings {
        if (intervalMinutes < 0 || intervalMinutes > MAX_INTERVAL_MINUTES) {
            throw new IllegalArgumentException(INTERVAL_KEY + " must be between 0 and " + MAX_INTERVAL_MINUTES
                    + " minutes, got: " + intervalMinutes);
        }
        if (keep < 1 || keep > MAX_KEEP) {
            throw new IllegalArgumentException(KEEP_KEY + " must be between 1 and " + MAX_KEEP + ", got: " + keep);
        }
    }

    /** Reads the two values; a missing value takes its default (60 minutes, keep 24). */
    public static BackupSettings parse(Object intervalMinutes, Object keep) {
        return new BackupSettings(whole(INTERVAL_KEY, intervalMinutes, 60), whole(KEEP_KEY, keep, 24));
    }

    public boolean scheduled() {
        return intervalMinutes > 0;
    }

    private static int whole(String key, Object value, int fallback) {
        if (value == null) {
            return fallback;
        }
        // YAML gives Integer for whole numbers; 1.5, "60" or true are rejected.
        if (!(value instanceof Integer number)) {
            throw new IllegalArgumentException(key + " must be a whole number, got: " + value);
        }
        return number;
    }
}
