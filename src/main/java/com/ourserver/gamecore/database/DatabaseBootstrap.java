package com.ourserver.gamecore.database;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Starts the database for the plugin: opens it and applies migrations, all within one
 * startup deadline. The caller, normally the server's main thread, waits for the result.
 *
 * <p>The main thread waits for database work only here and for the ledger type check that follows
 * in GameCoreServices, both before any player can join, and for closing the database on shutdown.
 */
public final class DatabaseBootstrap {

    private DatabaseBootstrap() {
    }

    /**
     * Opens the database and brings its schema up to date.
     *
     * <p>{@code settings.startupTimeout()} covers the whole of startup: opening and every
     * migration together. If anything fails or the deadline passes, the half-started manager
     * is closed (waiting at most {@code settings.shutdownTimeout()} plus the forced-close
     * wait) and {@link DatabaseStartupException} is thrown. Nothing is returned in that case,
     * so the caller can never end up holding a manager that did not start properly.
     *
     * <p>After a timeout, database work that was already running may still finish later, and
     * a migration that was in progress may still commit. That cannot activate anything: the
     * failure has already been reported, the manager is closed and refuses new work, and a
     * migration only ever commits whole. The next startup simply sees the newer version.
     *
     * @return a started manager; the caller must {@link DatabaseManager#close(Duration) close} it
     * @throws DatabaseStartupException if the database could not be started in time
     */
    public static DatabaseManager start(DatabaseSettings settings, Logger logger, List<Migration> migrations,
                                        Clock clock) {
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(logger, "logger");
        long deadline = System.nanoTime() + settings.startupTimeout().toNanos();

        DatabaseManager database = new DatabaseManager(settings.file(), logger);
        try {
            awaitBefore(deadline, database.open(), "opening the database", settings.startupTimeout());
            int recorded = awaitBefore(deadline, database.submitInternal(DatabaseBootstrap::recordedVersion),
                    "reading the schema version", settings.startupTimeout());
            if (recorded > 0 && recorded < migrations.size()) {
                // GDD 10.2: never change an existing schema without a copy to go back to.
                DatabaseBackups.BackupResult copy = awaitBefore(deadline, database.submitInternal(connection ->
                                DatabaseBackups.copyBeforeMigrating(connection, settings.file(), recorded, clock)),
                        "backing up before migrating", settings.startupTimeout());
                logger.info("Backed up the database before migrating from version " + recorded + ": "
                        + copy.file().getFileName());
            }
            MigrationResult result = awaitBefore(deadline,
                    new MigrationRunner(migrations, clock, logger).migrate(database),
                    "running migrations", settings.startupTimeout());
            logger.info("Database ready at schema version " + result.currentVersion());
            return database;
        } catch (DatabaseStartupException e) {
            closeAfterFailedStart(database, settings, logger, e);
            throw e;
        } catch (RuntimeException | Error e) {
            DatabaseStartupException failure = new DatabaseStartupException("Database startup failed", e);
            closeAfterFailedStart(database, settings, logger, failure);
            throw failure;
        }
    }

    // The highest applied version, or 0 for a new database. MigrationRunner checks the table properly.
    static int recordedVersion(java.sql.Connection connection) throws java.sql.SQLException {
        try (java.sql.PreparedStatement exists = connection.prepareStatement(
                "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'schema_version'");
             java.sql.ResultSet rows = exists.executeQuery()) {
            if (!rows.next() || rows.getInt(1) == 0) {
                return 0;
            }
        }
        try (java.sql.PreparedStatement max = connection.prepareStatement(
                "SELECT COALESCE(MAX(version), 0) FROM schema_version");
             java.sql.ResultSet rows = max.executeQuery()) {
            return rows.next() ? rows.getInt(1) : 0;
        }
    }

    private static <T> T awaitBefore(long deadline, CompletableFuture<T> future, String step, Duration timeout) {
        long remaining = deadline - System.nanoTime();
        try {
            if (remaining <= 0) {
                throw new TimeoutException();
            }
            return future.get(remaining, TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            throw new DatabaseStartupException("Database startup did not finish within " + timeout
                    + " (still " + step + ")", e);
        } catch (ExecutionException e) {
            throw new DatabaseStartupException("Database startup failed while " + step, e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DatabaseStartupException("Interrupted while " + step, e);
        }
    }

    private static void closeAfterFailedStart(DatabaseManager database, DatabaseSettings settings, Logger logger,
                                              DatabaseStartupException failure) {
        try {
            if (!database.close(settings.shutdownTimeout())) {
                failure.addSuppressed(new IllegalStateException(
                        "The database connection could not be confirmed closed after the failed startup"));
            }
        } catch (RuntimeException e) {
            failure.addSuppressed(e);
            logger.log(Level.SEVERE, "Error while cleaning up after a failed database startup", e);
        }
    }
}
