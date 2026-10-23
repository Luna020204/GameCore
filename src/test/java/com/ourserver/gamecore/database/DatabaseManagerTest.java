package com.ourserver.gamecore.database;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseManagerTest {

    private static final Logger LOGGER = Logger.getLogger(DatabaseManagerTest.class.getName());
    private static final long WAIT_SECONDS = 5;

    @TempDir
    Path tempDir;

    private DatabaseManager database;

    @AfterEach
    void closeDatabase() {
        if (database != null) {
            database.close();
        }
    }

    private DatabaseManager openDatabase(Path file) throws Exception {
        DatabaseManager opened = new DatabaseManager(file, LOGGER);
        opened.open().get(WAIT_SECONDS, TimeUnit.SECONDS);
        return opened;
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static Throwable failureOf(CompletableFuture<?> future) {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> future.get(WAIT_SECONDS, TimeUnit.SECONDS));
        return e.getCause();
    }

    @Test
    void openCreatesTheFileAndMissingFolders() throws Exception {
        Path file = tempDir.resolve("plugins/GameCore/gamecore.db");

        database = openDatabase(file);

        assertTrue(Files.isRegularFile(file));
    }

    @Test
    void openEnablesWalAndForeignKeys() throws Exception {
        database = openDatabase(tempDir.resolve("gamecore.db"));

        String journalMode = await(database.submit(connection -> queryString(connection, "PRAGMA journal_mode")));
        String foreignKeys = await(database.submit(connection -> queryString(connection, "PRAGMA foreign_keys")));

        assertEquals("wal", journalMode);
        assertEquals("1", foreignKeys);
    }

    @Test
    void workRunsOnOneDedicatedThread() throws Exception {
        database = openDatabase(tempDir.resolve("gamecore.db"));

        Thread first = await(database.submit(connection -> Thread.currentThread()));
        Thread second = await(database.submit(connection -> Thread.currentThread()));

        assertSame(first, second);
        assertEquals(DatabaseManager.THREAD_NAME, first.getName());
        assertNotSame(Thread.currentThread(), first);
    }

    @Test
    void submitFromTheDatabaseThreadThrowsInsteadOfDeadlocking() throws Exception {
        database = openDatabase(tempDir.resolve("gamecore.db"));

        Throwable thrown = await(database.submit(connection -> {
            try {
                // If this were queued, waiting for it here would block the thread forever.
                database.submit(inner -> 1).join();
                return null;
            } catch (IllegalStateException expected) {
                return expected;
            }
        }));

        assertInstanceOf(IllegalStateException.class, thrown);
    }

    @Test
    void closeFromTheDatabaseThreadThrows() throws Exception {
        database = openDatabase(tempDir.resolve("gamecore.db"));

        Throwable thrown = await(database.submit(connection -> {
            try {
                database.close();
                return null;
            } catch (IllegalStateException expected) {
                return expected;
            }
        }));

        assertInstanceOf(IllegalStateException.class, thrown);
    }

    @Test
    void sqlErrorFailsTheFutureWithDatabaseException() throws Exception {
        database = openDatabase(tempDir.resolve("gamecore.db"));

        CompletableFuture<Integer> future = database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("SELECT * FROM missing_table")) {
                statement.executeQuery();
                return 0;
            }
        });

        Throwable failure = failureOf(future);
        assertInstanceOf(DatabaseException.class, failure);
        assertInstanceOf(SQLException.class, failure.getCause());
    }

    @Test
    void submitBeforeOpenFails() {
        database = new DatabaseManager(tempDir.resolve("gamecore.db"), LOGGER);

        assertInstanceOf(IllegalStateException.class, failureOf(database.submit(connection -> 1)));
    }

    @Test
    void openFailsWhenThePathIsAFolder() throws Exception {
        Path folder = Files.createDirectory(tempDir.resolve("not-a-file"));
        database = new DatabaseManager(folder, LOGGER);

        assertInstanceOf(DatabaseException.class, failureOf(database.open()));
        // The failed open left no connection behind, so work is refused.
        assertInstanceOf(IllegalStateException.class, failureOf(database.submit(connection -> 1)));
    }

    @Test
    void openTwiceFails() throws Exception {
        database = openDatabase(tempDir.resolve("gamecore.db"));

        assertInstanceOf(IllegalStateException.class, failureOf(database.open()));
    }

    @Test
    void submitAfterCloseIsRejected() throws Exception {
        database = openDatabase(tempDir.resolve("gamecore.db"));
        database.close();

        assertInstanceOf(IllegalStateException.class, failureOf(database.submit(connection -> 1)));
    }

    @Test
    void closeLetsQueuedWorkFinishFirst() throws Exception {
        database = openDatabase(tempDir.resolve("gamecore.db"));
        AtomicBoolean finished = new AtomicBoolean();

        CompletableFuture<Void> slowWork = database.submit(connection -> {
            sleep(Duration.ofMillis(200));
            finished.set(true);
            return null;
        });
        database.close(Duration.ofSeconds(WAIT_SECONDS));

        assertTrue(finished.get());
        assertTrue(slowWork.isDone());
        assertFalse(slowWork.isCompletedExceptionally());
    }

    @Test
    void closeIsSafeToCallTwice() throws Exception {
        database = openDatabase(tempDir.resolve("gamecore.db"));

        database.close();
        database.close();
    }

    @Test
    void closeTimeoutInterruptsStuckWorkAndFailsWorkThatNeverStarted() throws Exception {
        database = openDatabase(tempDir.resolve("gamecore.db"));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch neverReleased = new CountDownLatch(1);

        CompletableFuture<Void> stuck = database.submit(connection -> {
            started.countDown();
            try {
                neverReleased.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted", e);
            }
            return null;
        });
        CompletableFuture<Integer> waiting = database.submit(connection -> 1);
        assertTrue(started.await(WAIT_SECONDS, TimeUnit.SECONDS));

        long startNanos = System.nanoTime();
        database.close(Duration.ofMillis(200));
        Duration closeTook = Duration.ofNanos(System.nanoTime() - startNanos);

        assertTrue(closeTook.compareTo(Duration.ofSeconds(WAIT_SECONDS)) < 0, "close() took " + closeTook);
        assertInstanceOf(IllegalStateException.class, failureOf(stuck));
        assertInstanceOf(IllegalStateException.class, failureOf(waiting));
    }

    @Test
    void dataSurvivesClosingAndReopening() throws Exception {
        Path file = tempDir.resolve("gamecore.db");
        database = openDatabase(file);
        await(database.submit(connection -> {
            try (PreparedStatement create = connection.prepareStatement(
                    "CREATE TABLE notes (id INTEGER PRIMARY KEY, text TEXT NOT NULL)")) {
                create.execute();
            }
            try (PreparedStatement insert = connection.prepareStatement("INSERT INTO notes (text) VALUES (?)")) {
                insert.setString(1, "kept after restart");
                return insert.executeUpdate();
            }
        }));
        database.close();

        database = openDatabase(file);
        String text = await(database.submit(connection -> queryString(connection, "SELECT text FROM notes")));

        assertEquals("kept after restart", text);
    }

    private static String queryString(java.sql.Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            return result.next() ? result.getString(1) : null;
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
