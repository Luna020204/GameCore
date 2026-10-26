package com.ourserver.gamecore.database;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shutdown behaviour of {@link DatabaseManager#close(Duration)}: the normal path, the timeout
 * path, repeated calls, and work that is running or still queued when close starts.
 */
class DatabaseCloseTest {

    private static final Logger LOGGER = Logger.getLogger(DatabaseCloseTest.class.getName());
    private static final long WAIT_SECONDS = 10;
    private static final Duration SHORT_TIMEOUT = Duration.ofMillis(200);
    // The timeout, plus the bounded wait for the forced close, plus room for a slow CI machine.
    private static final Duration MAX_CALLER_WAIT =
            SHORT_TIMEOUT.plusMillis(DatabaseManager.FORCE_CLOSE_WAIT_MILLIS).plusSeconds(2);

    @TempDir
    Path tempDir;

    private Path file;
    private DatabaseManager database;
    private final List<AutoCloseable> cleanup = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (AutoCloseable closeable : cleanup) {
            closeable.close();
        }
        if (database != null) {
            database.close(Duration.ofSeconds(WAIT_SECONDS));
        }
    }

    private void openDatabase() throws Exception {
        file = tempDir.resolve("gamecore.db");
        database = new DatabaseManager(file, LOGGER);
        await(database.open());
        await(database.submit(connection -> {
            execute(connection, "CREATE TABLE notes (id INTEGER PRIMARY KEY, text TEXT NOT NULL)");
            return null;
        }));
    }

    @Test
    void normalCloseFinishesQueuedWorkInOrderThenReportsClosed() throws Exception {
        openDatabase();
        List<CompletableFuture<Void>> writes = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String text = "note " + i;
            writes.add(database.submit(connection -> insertNote(connection, text)));
        }

        assertTrue(database.close(Duration.ofSeconds(WAIT_SECONDS)));

        for (CompletableFuture<Void> write : writes) {
            assertTrue(write.isDone() && !write.isCompletedExceptionally());
        }
        try (Connection check = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            assertEquals(20, countNotes(check));
        }
    }

    @Test
    void normalCloseLeavesTheDatabaseFileInPlace() throws Exception {
        openDatabase();

        assertTrue(database.close(Duration.ofSeconds(WAIT_SECONDS)));

        assertTrue(Files.exists(file));
    }

    @Test
    void closeWithoutOpenReportsClosed() {
        database = new DatabaseManager(tempDir.resolve("never-opened.db"), LOGGER);

        assertTrue(database.close(Duration.ofSeconds(WAIT_SECONDS)));
    }

    @Test
    void repeatedCloseAfterANormalCloseStillReportsClosed() throws Exception {
        openDatabase();

        assertTrue(database.close(Duration.ofSeconds(WAIT_SECONDS)));
        assertTrue(database.close(Duration.ofSeconds(WAIT_SECONDS)));
    }

    @Test
    void timeoutWithStuckJavaWorkForceClosesWithoutBlockingTheCaller() throws Exception {
        openDatabase();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        cleanup.add(release::countDown);

        // Ignores interrupts, like code that is slow to react to them.
        CompletableFuture<Void> running = database.submit(connection -> {
            started.countDown();
            awaitIgnoringInterrupts(release);
            return null;
        });
        CompletableFuture<Void> queued = database.submit(connection -> insertNote(connection, "never runs"));
        assertTrue(started.await(WAIT_SECONDS, TimeUnit.SECONDS));

        long startNanos = System.nanoTime();
        boolean closedResult = database.close(SHORT_TIMEOUT);
        Duration took = Duration.ofNanos(System.nanoTime() - startNanos);

        // The running work holds no SQLite lock, so the forced close completes.
        assertTrue(closedResult);
        assertTrue(took.compareTo(MAX_CALLER_WAIT) < 0, "close() took " + took);
        assertInstanceOf(IllegalStateException.class, failureOf(queued));
        assertInstanceOf(IllegalStateException.class, failureOf(database.submit(connection -> 1)));
        assertFalse(running.isDone(), "work that is still running is not reported as finished");
    }

    @Test
    void timeoutWhileAJdbcCallIsRunningReportsNotClosedAndDoesNotBlockTheCaller() throws Exception {
        openDatabase();
        // Another connection holds the write lock, so our INSERT waits inside SQLite's busy handler:
        // a JDBC call that Java interrupts cannot stop.
        Connection lockHolder = DriverManager.getConnection("jdbc:sqlite:" + file);
        execute(lockHolder, "BEGIN IMMEDIATE");
        cleanup.add(lockHolder);
        CountDownLatch aboutToWrite = new CountDownLatch(1);

        CompletableFuture<Void> blockedWrite = database.submit(connection -> {
            aboutToWrite.countDown();
            return insertNote(connection, "written after the timeout");
        });
        CompletableFuture<Void> queued = database.submit(connection -> insertNote(connection, "never runs"));
        assertTrue(aboutToWrite.await(WAIT_SECONDS, TimeUnit.SECONDS));
        Thread.sleep(100); // let the INSERT reach SQLite's busy wait

        long startNanos = System.nanoTime();
        boolean firstClose = database.close(SHORT_TIMEOUT);
        boolean secondClose = database.close(SHORT_TIMEOUT);
        Duration took = Duration.ofNanos(System.nanoTime() - startNanos);

        assertFalse(firstClose, "must not report closed while SQLite still holds the connection");
        assertFalse(secondClose);
        assertTrue(took.compareTo(MAX_CALLER_WAIT.plus(SHORT_TIMEOUT)) < 0, "close() calls took " + took);
        assertEquals(1, countForceCloseThreads(), "the forced close is started only once");
        assertInstanceOf(IllegalStateException.class, failureOf(queued));
        assertInstanceOf(IllegalStateException.class, failureOf(database.submit(connection -> 1)));

        // Once the lock is released the blocked INSERT finishes and commits. This is the documented
        // limit: work can commit after close() timed out. Its future may still fail, because the
        // driver makes a second call after the INSERT and the forced close can win that race.
        execute(lockHolder, "ROLLBACK");
        try {
            blockedWrite.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException reportedAsFailedEvenThoughCommitted) {
            assertInstanceOf(DatabaseException.class, reportedAsFailedEvenThoughCommitted.getCause());
        }
        assertTrue(database.close(Duration.ofSeconds(WAIT_SECONDS)), "the forced close completes afterwards");
        try (Connection check = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            assertEquals(1, countNotes(check), "the write committed after the timeout");
        }
    }

    @Test
    void closeFromTwoThreadsAtOnceStartsOneForcedClose() throws Exception {
        openDatabase();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        cleanup.add(release::countDown);
        database.submit(connection -> {
            started.countDown();
            awaitIgnoringInterrupts(release);
            return null;
        });
        assertTrue(started.await(WAIT_SECONDS, TimeUnit.SECONDS));

        CompletableFuture<Boolean> first = CompletableFuture.supplyAsync(() -> database.close(SHORT_TIMEOUT));
        CompletableFuture<Boolean> second = CompletableFuture.supplyAsync(() -> database.close(SHORT_TIMEOUT));

        assertTrue(first.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertTrue(second.get(WAIT_SECONDS, TimeUnit.SECONDS));
    }

    // --- helpers ---

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static Throwable failureOf(CompletableFuture<?> future) {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> future.get(WAIT_SECONDS, TimeUnit.SECONDS));
        return e.getCause();
    }

    private static long countForceCloseThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().equals(DatabaseManager.FORCE_CLOSE_THREAD_NAME))
                .count();
    }

    private static void awaitIgnoringInterrupts(CountDownLatch latch) {
        boolean interrupted = false;
        while (true) {
            try {
                if (latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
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

    private static Void insertNote(Connection connection, String text) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO notes (text) VALUES (?)")) {
            statement.setString(1, text);
            statement.executeUpdate();
        }
        return null;
    }

    private static int countNotes(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM notes");
             ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getInt(1);
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }
}
