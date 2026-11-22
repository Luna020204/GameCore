package com.ourserver.gamecore.database;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Copies of the SQLite database (GDD 10.1, 10.3) in a {@code backups} folder next to it.
 *
 * <ul>
 *   <li><b>Scheduled</b> copies, {@code gamecore-<UTC time>.db}: only the newest {@code keep} are kept.</li>
 *   <li><b>Pre-migration</b> copies, {@code premigration-v<from>-<UTC time>.db}: made by
 *       {@link DatabaseBootstrap} before it changes an existing schema. Never deleted automatically.</li>
 * </ul>
 *
 * A copy is made with {@code VACUUM INTO} on the database thread, so it is a consistent snapshot
 * even while the server writes, and is then checked with {@code PRAGMA quick_check} on its own
 * read-only connection. A copy that fails the check is deleted and the future fails.
 */
public final class DatabaseBackups {

    static final String SCHEDULED_PREFIX = "gamecore-";
    static final String PRE_MIGRATION_PREFIX = "premigration-";
    static final String SUFFIX = ".db";
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final DatabaseManager database;
    private final Path folder;
    private final int keep;
    private final Clock clock;
    private final Logger logger;

    public DatabaseBackups(DatabaseManager database, int keep, Clock clock, Logger logger) {
        this.database = Objects.requireNonNull(database, "database");
        this.folder = folderFor(database.file());
        if (keep < 1) {
            throw new IllegalArgumentException("keep must be at least 1: " + keep);
        }
        this.keep = keep;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /** The folder backups of {@code databaseFile} go to. */
    public static Path folderFor(Path databaseFile) {
        return databaseFile.toAbsolutePath().getParent().resolve("backups");
    }

    /** Makes a scheduled copy now, checks it, then deletes the oldest scheduled copies beyond {@code keep}. */
    public CompletableFuture<BackupResult> backup() {
        Path target = target(folder, SCHEDULED_PREFIX, clock);
        return database.submitInternal(connection -> {
            BackupResult result = copy(connection, target);
            prune(folder, keep).forEach(old -> logger.info("Deleted old database backup " + old.getFileName()));
            return result;
        });
    }

    /** Scheduled copies, newest first. */
    public List<Path> scheduled() throws IOException {
        return list(folder, SCHEDULED_PREFIX);
    }

    // Called by DatabaseBootstrap on the database thread before migrating from version `from`.
    static BackupResult copyBeforeMigrating(Connection connection, Path databaseFile, int from, Clock clock)
            throws SQLException {
        return copy(connection, target(folderFor(databaseFile), PRE_MIGRATION_PREFIX + "v" + from + "-", clock));
    }

    static BackupResult copy(Connection connection, Path target) throws SQLException {
        try {
            Files.createDirectories(target.getParent());
        } catch (IOException e) {
            throw new SQLException("Could not create the backup folder " + target.getParent(), e);
        }
        try (PreparedStatement statement = connection.prepareStatement("VACUUM INTO ?")) {
            statement.setString(1, target.toString());
            statement.execute();
        }
        try {
            return verify(target);
        } catch (SQLException | RuntimeException e) {
            try {
                Files.deleteIfExists(target);
            } catch (IOException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    /** Opens a copy read-only and checks it: {@code quick_check} must pass. Returns its schema version and size. */
    public static BackupResult verify(Path file) throws SQLException {
        if (!Files.isRegularFile(file)) {
            throw new SQLException("Backup file is missing: " + file);
        }
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:file:" + file.toAbsolutePath()
                .toString().replace('\\', '/') + "?mode=ro")) {
            try (PreparedStatement statement = connection.prepareStatement("PRAGMA quick_check");
                 ResultSet rows = statement.executeQuery()) {
                String first = rows.next() ? rows.getString(1) : null;
                if (!"ok".equals(first)) {
                    throw new SQLException("Backup " + file.getFileName() + " failed quick_check: " + first);
                }
            }
            int version = 0;
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'schema_version'");
                 ResultSet rows = statement.executeQuery()) {
                if (rows.next() && rows.getInt(1) == 1) {
                    try (PreparedStatement max = connection.prepareStatement(
                            "SELECT COALESCE(MAX(version), 0) FROM schema_version");
                         ResultSet versions = max.executeQuery()) {
                        versions.next();
                        version = versions.getInt(1);
                    }
                }
            }
            return new BackupResult(file, version, Files.size(file));
        } catch (IOException e) {
            throw new SQLException("Could not read the size of " + file, e);
        }
    }

    static Path target(Path folder, String prefix, Clock clock) {
        String stamp = TIME.format(clock.instant());
        Path target = folder.resolve(prefix + stamp + SUFFIX);
        for (int i = 1; Files.exists(target); i++) {
            target = folder.resolve(prefix + stamp + "-" + i + SUFFIX);
        }
        return target;
    }

    // Deletes the oldest scheduled copies beyond `keep`; returns what it deleted. Pre-migration copies are never touched.
    static List<Path> prune(Path folder, int keep) {
        List<Path> deleted = new ArrayList<>();
        try {
            List<Path> copies = list(folder, SCHEDULED_PREFIX);
            for (Path old : copies.subList(Math.min(keep, copies.size()), copies.size())) {
                if (Files.deleteIfExists(old)) {
                    deleted.add(old);
                }
            }
        } catch (IOException e) {
            // A failed cleanup leaves extra copies; it must not fail the backup that just succeeded.
        }
        return deleted;
    }

    // Names sort by time because the timestamp is fixed-width UTC; newest first.
    static List<Path> list(Path folder, String prefix) throws IOException {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(file -> {
                String name = file.getFileName().toString();
                return name.startsWith(prefix) && name.endsWith(SUFFIX) && Files.isRegularFile(file);
            }).sorted(Comparator.comparing((Path file) -> file.getFileName().toString()).reversed()).toList();
        }
    }

    /** A checked copy: where it is, the schema version inside it, and its size in bytes. */
    public record BackupResult(Path file, int schemaVersion, long sizeBytes) {
    }
}
