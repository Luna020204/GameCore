package com.ourserver.gamecore.database;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Fail-closed behaviour: once a JVM Error reaches the database thread, the manager is FAILED,
 * refuses all work, cancels queued work and closes its connection.
 */
class DatabaseFailClosedTest {

    private static final Logger LOGGER = Logger.getLogger(DatabaseFailClosedTest.class.getName());
    private static final long WAIT_SECONDS = 10;

    @TempDir
    Path tempDir;

    private Path file;
    private DatabaseManager database;

    @AfterEach
    void closeDatabase() {
        if (database != null) {
            database.close(Duration.ofSeconds(WAIT_SECONDS));
        }
    }

    private void openDatabase(UnaryOperator<Connection> decorator) throws Exception {
        file = tempDir.resolve("gamecore.db");
        database = new DatabaseManager(file, LOGGER, decorator);
        await(database.open());
        await(database.submit(connection -> {
            execute(connection, "CREATE TABLE notes (id INTEGER PRIMARY KEY, text TEXT NOT NULL)");
            return null;
        }));
    }

    private void openDatabase() throws Exception {
        openDatabase(UnaryOperator.identity());
    }

    @Test
    void errorInPlainWorkMarksTheManagerFailed() throws Exception {
        openDatabase();
        SimulatedFatalError thrown = new SimulatedFatalError("plain work");

        CompletableFuture<Void> future = database.submit(connection -> {
            throw thrown;
        });

        assertSame(thrown, failureOf(future), "the Error itself is reported, not swallowed");
        assertTrue(database.isFailed());
    }

    @Test
    void errorInATransactionMarksFailedAndRollsBack() throws Exception {
        openDatabase();
        SimulatedFatalError thrown = new SimulatedFatalError("in transaction");

        CompletableFuture<Void> future = database.inTransaction(connection -> {
            insertNote(connection, "rolled back");
            throw thrown;
        });

        assertSame(thrown, failureOf(future));
        assertTrue(database.isFailed());
        assertEquals(0, countNotesInFile());
    }

    @Test
    void errorDuringRollbackOfAnSqlFailureMarksFailedAndKeepsBothProblems() throws Exception {
        SimulatedFatalError rollbackError = new SimulatedFatalError("rollback");
        AtomicBoolean armed = new AtomicBoolean();
        openDatabase(real -> failingOnSql(real, "ROLLBACK", rollbackError, armed));

        CompletableFuture<Void> future = database.inTransaction(connection -> {
            insertNote(connection, "half done");
            armed.set(true); // the next ROLLBACK is the manager's own, for this failed transaction
            execute(connection, "INSERT INTO missing_table VALUES (1)");
            return null;
        });

        Throwable failure = failureOf(future);
        assertInstanceOf(DatabaseException.class, failure);
        SQLException original = assertInstanceOf(SQLException.class, failure.getCause());
        assertTrue(Arrays.asList(original.getSuppressed()).contains(rollbackError),
                "the rollback Error is kept as suppressed on the original SQLException");
        assertTrue(database.isFailed());
        // The connection was closed instead of committing, so SQLite rolled the insert back.
        assertEquals(0, countNotesInFile());
    }

    @Test
    void secondErrorDuringRollbackKeepsTheFirstErrorAsTheReportedFailure() throws Exception {
        SimulatedFatalError rollbackError = new SimulatedFatalError("rollback");
        AtomicBoolean armed = new AtomicBoolean();
        openDatabase(real -> failingOnSql(real, "ROLLBACK", rollbackError, armed));
        SimulatedFatalError workError = new SimulatedFatalError("work");

        CompletableFuture<Void> future = database.inTransaction(connection -> {
            insertNote(connection, "half done");
            armed.set(true);
            throw workError;
        });

        assertSame(workError, failureOf(future));
        assertTrue(Arrays.asList(workError.getSuppressed()).contains(rollbackError));
        assertTrue(database.isFailed());
        assertEquals(0, countNotesInFile());
    }

    @Test
    void failedManagerRefusesNewWork() throws Exception {
        openDatabase();
        SimulatedFatalError thrown = new SimulatedFatalError("plain work");
        failureOf(database.submit(connection -> {
            throw thrown;
        }));

        Throwable submitRefused = failureOf(database.submit(connection -> 1));
        Throwable transactionRefused = failureOf(database.inTransaction(connection -> 1));

        assertInstanceOf(IllegalStateException.class, submitRefused);
        assertInstanceOf(IllegalStateException.class, transactionRefused);
        assertTrue(submitRefused.getMessage().contains("FAILED"));
        assertSame(thrown, submitRefused.getCause());
    }

    @Test
    void queuedWorkDoesNotRunAfterAFailure() throws Exception {
        openDatabase();
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean queuedWorkRan = new AtomicBoolean();

        CompletableFuture<Void> failing = database.submit(connection -> {
            await(release);
            throw new SimulatedFatalError("plain work");
        });
        CompletableFuture<Void> queued = database.submit(connection -> {
            queuedWorkRan.set(true);
            return insertNote(connection, "must not be written");
        });
        release.countDown();

        assertInstanceOf(SimulatedFatalError.class, failureOf(failing));
        Throwable queuedFailure = failureOf(queued);
        assertInstanceOf(IllegalStateException.class, queuedFailure);
        assertTrue(queuedFailure.getMessage().contains("FAILED"));
        assertFalse(queuedWorkRan.get());
        assertEquals(0, countNotesInFile());
    }

    @Test
    void failedManagerReleasesItsConnection() throws Exception {
        openDatabase();
        failureOf(database.submit(connection -> {
            throw new SimulatedFatalError("plain work");
        }));

        // A write through another connection succeeds at once: no lock or open transaction is left.
        try (Connection other = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            execute(other, "PRAGMA busy_timeout = 0");
            insertNote(other, "written by another connection");
            assertEquals(1, countNotes(other));
        }
    }

    @Test
    void closeAfterAFailureIsQuickAndReportsClosed() throws Exception {
        openDatabase();
        failureOf(database.submit(connection -> {
            throw new SimulatedFatalError("plain work");
        }));

        long startNanos = System.nanoTime();
        boolean closedResult = database.close(Duration.ofMillis(200));
        Duration took = Duration.ofNanos(System.nanoTime() - startNanos);

        assertTrue(closedResult);
        assertTrue(took.compareTo(Duration.ofSeconds(2)) < 0, "close() took " + took);
        assertTrue(database.close(Duration.ofMillis(200)), "closing again is still safe");
    }

    @Test
    void findErrorLooksThroughCausesAndSuppressedExceptions() {
        SimulatedFatalError hidden = new SimulatedFatalError("hidden");
        SQLException sql = new SQLException("original");
        sql.addSuppressed(hidden);
        DatabaseException wrapped = new DatabaseException("wrapped", sql);

        assertSame(hidden, DatabaseManager.findError(wrapped));
        assertEquals(null, DatabaseManager.findError(new DatabaseException("plain", new SQLException("x"))));
    }

    // --- helpers ---

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(WAIT_SECONDS, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static Throwable failureOf(CompletableFuture<?> future) {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> future.get(WAIT_SECONDS, TimeUnit.SECONDS));
        return e.getCause();
    }

    private int countNotesInFile() throws SQLException {
        try (Connection check = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            return countNotes(check);
        }
    }

    private static int countNotes(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM notes");
             ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getInt(1);
        }
    }

    private static Void insertNote(Connection connection, String text) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO notes (text) VALUES (?)")) {
            statement.setString(1, text);
            statement.executeUpdate();
        }
        return null;
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    /**
     * Wraps a real connection so that, once armed, preparing one SQL text (the manager's own
     * ROLLBACK) throws the given Error, once.
     */
    private static Connection failingOnSql(Connection real, String sql, Error error, AtomicBoolean armed) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("prepareStatement") && sql.equals(args[0]) && armed.getAndSet(false)) {
                        throw error;
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /** Stands in for a fatal JVM error such as OutOfMemoryError. */
    private static final class SimulatedFatalError extends Error {
        SimulatedFatalError(String where) {
            super("simulated fatal error in " + where);
        }
    }
}
