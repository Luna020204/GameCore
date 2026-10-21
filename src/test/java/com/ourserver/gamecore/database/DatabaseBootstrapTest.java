package com.ourserver.gamecore.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseBootstrapTest {

    private static final Logger LOGGER = Logger.getLogger(DatabaseBootstrapTest.class.getName());
    private static final Clock CLOCK = Clock.systemUTC();
    private static final Migration V1 = Migration.ofStatements(1, "Create alpha table",
            "CREATE TABLE alpha (id INTEGER PRIMARY KEY)");

    @TempDir
    Path tempDir;

    private DatabaseSettings settings(Path file, Duration startup, Duration shutdown) {
        return new DatabaseSettings(file, startup, shutdown);
    }

    private DatabaseSettings defaultSettings() {
        return settings(tempDir.resolve("gamecore.db"), Duration.ofSeconds(10), Duration.ofSeconds(5));
    }

    @Test
    void startOpensAndMigrates() throws Exception {
        DatabaseManager database = DatabaseBootstrap.start(defaultSettings(), LOGGER, List.of(V1), CLOCK);
        try {
            int version = database.submit(connection -> queryInt(connection,
                    "SELECT MAX(version) FROM schema_version")).get(5, TimeUnit.SECONDS);
            assertEquals(1, version);
        } finally {
            assertTrue(database.close(Duration.ofSeconds(5)));
        }
    }

    @Test
    void openFailureIsReported() throws Exception {
        Path folder = Files.createDirectory(tempDir.resolve("not-a-file"));

        DatabaseStartupException e = assertThrows(DatabaseStartupException.class,
                () -> DatabaseBootstrap.start(settings(folder, Duration.ofSeconds(10), Duration.ofSeconds(5)),
                        LOGGER, List.of(V1), CLOCK));

        assertTrue(e.getMessage().contains("opening"), e.getMessage());
        assertInstanceOf(DatabaseException.class, e.getCause());
    }

    @Test
    void migrationFailureIsReportedAndTheFileIsReleased() throws Exception {
        Path file = tempDir.resolve("gamecore.db");
        Migration broken = Migration.ofStatements(1, "Broken", "NOT VALID SQL");

        DatabaseStartupException e = assertThrows(DatabaseStartupException.class,
                () -> DatabaseBootstrap.start(settings(file, Duration.ofSeconds(10), Duration.ofSeconds(5)),
                        LOGGER, List.of(broken), CLOCK));

        assertInstanceOf(MigrationException.class, e.getCause());
        assertFileReleased(file);
    }

    @Test
    void oneDeadlineCoversTheWholeStartup() {
        // Each migration fits in the timeout on its own; together they do not.
        Migration slowV1 = sleeping(1, Duration.ofMillis(700));
        Migration slowV2 = sleeping(2, Duration.ofMillis(700));
        Duration startup = Duration.ofSeconds(1);
        Duration shutdown = Duration.ofMillis(500);

        long startNanos = System.nanoTime();
        DatabaseStartupException e = assertThrows(DatabaseStartupException.class,
                () -> DatabaseBootstrap.start(settings(tempDir.resolve("gamecore.db"), startup, shutdown),
                        LOGGER, List.of(slowV1, slowV2), CLOCK));
        Duration took = Duration.ofNanos(System.nanoTime() - startNanos);

        assertTrue(e.getMessage().contains("did not finish within"), e.getMessage());
        Duration bound = startup.plus(shutdown).plusMillis(DatabaseManager.FORCE_CLOSE_WAIT_MILLIS).plusSeconds(2);
        assertTrue(took.compareTo(bound) < 0, "start() took " + took);
    }

    @Test
    void workStillRunningAfterTheTimeoutCannotLeaveAHalfAppliedMigration() throws Exception {
        Path file = tempDir.resolve("gamecore.db");
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // Ignores interrupts, then tries to finish after startup has already given up.
        Migration stubborn = new Migration(1, "Create alpha table", connection -> {
            try (PreparedStatement create = connection.prepareStatement("CREATE TABLE alpha (id INTEGER)")) {
                create.execute();
            }
            inside.countDown();
            awaitIgnoringInterrupts(release);
            return null;
        });

        long startNanos = System.nanoTime();
        assertThrows(DatabaseStartupException.class,
                () -> DatabaseBootstrap.start(settings(file, Duration.ofMillis(300), Duration.ofMillis(300)),
                        LOGGER, List.of(stubborn), CLOCK));
        Duration took = Duration.ofNanos(System.nanoTime() - startNanos);
        assertTrue(inside.await(5, TimeUnit.SECONDS));
        release.countDown();
        Thread.sleep(200); // let the late work try to finish

        assertTrue(took.compareTo(Duration.ofSeconds(4)) < 0, "start() took " + took);
        try (Connection check = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            boolean tableExists = queryInt(check,
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'alpha'") == 1;
            int versionRows = queryInt(check, "SELECT COUNT(*) FROM schema_version");
            // All or nothing: the table and its version row are never found apart.
            assertEquals(tableExists ? 1 : 0, versionRows);
        }
    }

    @Test
    void errorDuringStartupIsReportedAndNotSwallowed() {
        Migration fatal = new Migration(1, "Fatal", connection -> {
            throw new SimulatedFatalError();
        });

        DatabaseStartupException e = assertThrows(DatabaseStartupException.class,
                () -> DatabaseBootstrap.start(defaultSettings(), LOGGER, List.of(fatal), CLOCK));

        assertInstanceOf(SimulatedFatalError.class, e.getCause());
    }

    // --- helpers ---

    private static Migration sleeping(int version, Duration duration) {
        return new Migration(version, "Sleeps " + version, connection -> {
            try {
                Thread.sleep(duration);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted", e);
            }
            return null;
        });
    }

    private static void awaitIgnoringInterrupts(CountDownLatch latch) {
        boolean interrupted = false;
        while (true) {
            try {
                if (latch.await(10, TimeUnit.SECONDS)) {
                    break;
                }
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    // Proves no connection is left open: on Windows an open SQLite file cannot be renamed, and on
    // every system a write with no busy wait would fail if a lock or transaction were left behind.
    private static void assertFileReleased(Path file) throws Exception {
        try (Connection other = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            try (PreparedStatement statement = other.prepareStatement("PRAGMA busy_timeout = 0")) {
                statement.execute();
            }
            try (PreparedStatement statement = other.prepareStatement("CREATE TABLE probe (id INTEGER)")) {
                statement.execute();
            }
        }
        Path moved = file.resolveSibling("moved.db");
        Files.move(file, moved);
        Files.move(moved, file);
    }

    private static int queryInt(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getInt(1);
        }
    }

    private static final class SimulatedFatalError extends Error {
        SimulatedFatalError() {
            super("simulated fatal error during startup");
        }
    }
}
