package com.ourserver.gamecore.database;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;

/**
 * Validated database settings: where the file lives and how long startup and shutdown may take.
 *
 * <p>{@link #parse} turns raw config values into settings and rejects anything unsafe or
 * nonsensical with an {@link IllegalArgumentException} that names the config key.
 *
 * @param file            absolute path of the database file, inside the plugin's data folder
 * @param startupTimeout  limit for opening the database and running migrations, together
 * @param shutdownTimeout limit for finishing queued work and closing the connection
 */
public record DatabaseSettings(Path file, Duration startupTimeout, Duration shutdownTimeout) {

    static final String FILE_KEY = "database.file";
    static final String STARTUP_TIMEOUT_KEY = "database.startup-timeout-seconds";
    static final String SHUTDOWN_TIMEOUT_KEY = "database.shutdown-timeout-seconds";

    static final long MAX_STARTUP_TIMEOUT_SECONDS = 300;
    // Shutdown runs on the server's main thread, so it is kept short.
    static final long MAX_SHUTDOWN_TIMEOUT_SECONDS = 60;

    public DatabaseSettings {
        Objects.requireNonNull(file, "file");
        requirePositive(startupTimeout, "startupTimeout");
        requirePositive(shutdownTimeout, "shutdownTimeout");
    }

    /**
     * Builds settings from raw config values.
     *
     * @param dataFolder      the plugin's data folder; the database must stay inside it
     * @param file            value of {@value #FILE_KEY}: a relative path such as {@code gamecore.db}
     * @param startupTimeout  value of {@value #STARTUP_TIMEOUT_KEY}: whole seconds
     * @param shutdownTimeout value of {@value #SHUTDOWN_TIMEOUT_KEY}: whole seconds
     * @throws IllegalArgumentException if any value is missing, of the wrong type, out of range,
     *     or would put the database outside the data folder
     */
    public static DatabaseSettings parse(Path dataFolder, Object file, Object startupTimeout, Object shutdownTimeout) {
        Objects.requireNonNull(dataFolder, "dataFolder");
        return new DatabaseSettings(
                resolveFile(dataFolder, file),
                seconds(STARTUP_TIMEOUT_KEY, startupTimeout, MAX_STARTUP_TIMEOUT_SECONDS),
                seconds(SHUTDOWN_TIMEOUT_KEY, shutdownTimeout, MAX_SHUTDOWN_TIMEOUT_SECONDS));
    }

    /**
     * Checks on disk that the database cannot escape the data folder through a symbolic link:
     * the nearest existing folder above the file, and the file itself if it exists, must
     * resolve to a real path inside the data folder's real path.
     *
     * <p>This is a startup check. Someone who can change links on the server's disk between
     * this check and the file being opened is out of scope; they already control the server.
     *
     * @throws IllegalArgumentException if the real location is outside the data folder
     */
    public void checkRealPathInside(Path dataFolder) {
        try {
            Files.createDirectories(dataFolder);
            Path realFolder = dataFolder.toRealPath();
            Path existing = file;
            while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
                existing = existing.getParent();
            }
            if (existing == null || !existing.toRealPath().startsWith(realFolder)) {
                throw new IllegalArgumentException(FILE_KEY + " resolves to " + (existing == null ? "nothing"
                        : existing.toRealPath()) + ", outside the plugin folder " + realFolder
                        + " (through a symbolic link?)");
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not check the real location of " + file, e);
        }
    }

    private static Path resolveFile(Path dataFolder, Object value) {
        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException(FILE_KEY + " must be a file name such as \"gamecore.db\", got: "
                    + describe(value));
        }
        Path relative;
        try {
            relative = Path.of(text);
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException(FILE_KEY + " is not a valid path: \"" + text + "\"", e);
        }
        // getRoot() also catches Windows paths like "\db" or "C:db", which are not "absolute".
        if (relative.isAbsolute() || relative.getRoot() != null) {
            throw new IllegalArgumentException(FILE_KEY + " must be relative to the plugin folder, got: \"" + text + "\"");
        }
        for (Path part : relative) {
            if (part.toString().equals("..")) {
                throw new IllegalArgumentException(FILE_KEY + " must not contain \"..\", got: \"" + text + "\"");
            }
        }
        Path folder = dataFolder.toAbsolutePath().normalize();
        Path resolved = folder.resolve(relative).normalize();
        if (!resolved.startsWith(folder) || resolved.equals(folder)) {
            throw new IllegalArgumentException(FILE_KEY + " must name a file inside the plugin folder, got: \""
                    + text + "\"");
        }
        return resolved;
    }

    private static Duration seconds(String key, Object value, long max) {
        // Only whole numbers. YAML gives Integer or Long for those; 1.5, "30" or true are rejected.
        if (!(value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(key + " must be a whole number of seconds, got: " + describe(value));
        }
        long seconds = ((Number) value).longValue();
        if (seconds < 1 || seconds > max) {
            throw new IllegalArgumentException(key + " must be between 1 and " + max + " seconds, got: " + seconds);
        }
        return Duration.ofSeconds(seconds);
    }

    private static void requirePositive(Duration duration, String name) {
        Objects.requireNonNull(duration, name);
        if (duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException(name + " must be positive, got: " + duration);
        }
    }

    private static String describe(Object value) {
        if (value == null) {
            return "nothing (the key is missing)";
        }
        return "\"" + value + "\" (" + value.getClass().getSimpleName() + ")";
    }
}
