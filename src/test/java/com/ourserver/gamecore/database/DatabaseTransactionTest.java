package com.ourserver.gamecore.database;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseTransactionTest {

    private static final Logger LOGGER = Logger.getLogger(DatabaseTransactionTest.class.getName());
    private static final long WAIT_SECONDS = 5;

    @TempDir
    Path tempDir;

    private Path file;
    private DatabaseManager database;

    @BeforeEach
    void openDatabaseWithTable() throws Exception {
        file = tempDir.resolve("gamecore.db");
        database = new DatabaseManager(file, LOGGER);
        await(database.open());
        await(database.submit(connection -> {
            execute(connection, "CREATE TABLE notes (id INTEGER PRIMARY KEY, text TEXT NOT NULL)");
            return null;
        }));
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    @Test
    void commitsWhenTheWorkSucceeds() throws Exception {
        int inserted = await(database.inTransaction(connection -> {
            insertNote(connection, "first");
            insertNote(connection, "second");
            return 2;
        }));

        assertEquals(2, inserted);
        assertEquals(2, countNotes());
    }

    @Test
    void workRunsInsideAnOpenTransaction() throws Exception {
        boolean autoCommitInside = await(database.inTransaction(Connection::getAutoCommit));

        assertFalse(autoCommitInside);
    }

    @Test
    void beginTakesTheWriteLockBeforeTheWorkRuns() throws Exception {
        // No write has happened yet, so only an explicit BEGIN IMMEDIATE holds the write lock here.
        boolean otherWriterBlocked = await(database.inTransaction(connection -> {
            try (Connection other = DriverManager.getConnection("jdbc:sqlite:" + file)) {
                execute(other, "PRAGMA busy_timeout = 0");
                try {
                    execute(other, "BEGIN IMMEDIATE");
                    execute(other, "ROLLBACK");
                    return false;
                } catch (SQLException expectedBusy) {
                    return true;
                }
            }
        }));

        assertTrue(otherWriterBlocked);
    }

    @Test
    void rollsBackOnSqlException() throws Exception {
        CompletableFuture<Void> future = database.inTransaction(connection -> {
            insertNote(connection, "should disappear");
            execute(connection, "INSERT INTO missing_table VALUES (1)");
            return null;
        });

        Throwable failure = failureOf(future);
        assertInstanceOf(DatabaseException.class, failure);
        assertInstanceOf(SQLException.class, failure.getCause());
        assertEquals(0, countNotes());
    }

    @Test
    void rollsBackOnRuntimeExceptionAndReportsItUnchanged() throws Exception {
        IllegalArgumentException thrown = new IllegalArgumentException("bad input");

        CompletableFuture<Void> future = database.inTransaction(connection -> {
            insertNote(connection, "should disappear");
            throw thrown;
        });

        assertSame(thrown, failureOf(future));
        assertEquals(0, countNotes());
    }

    @Test
    void rollsBackOnErrorAndStillReportsTheError() throws Exception {
        SimulatedFatalError thrown = new SimulatedFatalError();

        CompletableFuture<Void> future = database.inTransaction(connection -> {
            insertNote(connection, "should disappear");
            throw thrown;
        });

        assertSame(thrown, failureOf(future));
        // The manager is now FAILED and refuses work, so check the data through another connection.
        try (Connection check = openSeparateConnection()) {
            assertEquals(0, countNotes(check));
        }
        assertTrue(database.isFailed());
    }

    @Test
    void autoCommitIsRestoredAfterSuccessAndAfterFailure() throws Exception {
        await(database.inTransaction(connection -> insertNote(connection, "ok")));
        assertTrue(await(database.submit(Connection::getAutoCommit)));

        failureOf(database.inTransaction(connection -> {
            throw new IllegalStateException("fail");
        }));
        assertTrue(await(database.submit(Connection::getAutoCommit)));
    }

    @Test
    void connectionKeepsWorkingAfterAFailedTransaction() throws Exception {
        failureOf(database.inTransaction(connection -> {
            insertNote(connection, "rolled back");
            execute(connection, "THIS IS NOT SQL");
            return null;
        }));

        await(database.inTransaction(connection -> insertNote(connection, "after failure")));

        assertEquals(1, countNotes());
    }

    @Test
    void nestedTransactionFromInsideATransactionIsRejected() throws Exception {
        Throwable nested = await(database.inTransaction(connection -> {
            try {
                database.inTransaction(inner -> 1);
                return null;
            } catch (IllegalStateException expected) {
                return expected;
            }
        }));

        assertInstanceOf(IllegalStateException.class, nested);
    }

    @Test
    void transactionIsRejectedWhenTheConnectionIsAlreadyInOne() throws Exception {
        try (Connection connection = openSeparateConnection()) {
            connection.setAutoCommit(false);

            assertThrows(IllegalStateException.class,
                    () -> DatabaseManager.runInTransaction(connection, c -> 1));
        }
    }

    @Test
    void commitFailureRollsBackAndReportsTheCommitError() throws Exception {
        try (Connection real = openSeparateConnection()) {
            Connection failingCommit = failing(real, "commit");

            SQLException thrown = assertThrows(SQLException.class,
                    () -> DatabaseManager.runInTransaction(failingCommit, c -> insertNote(c, "never committed")));

            assertTrue(thrown.getMessage().contains("commit"));
            assertTrue(real.getAutoCommit());
            assertEquals(0, countNotes(real));
        }
    }

    @Test
    void failedRollbackIsSuppressedAndTheHalfDoneWorkIsNotCommitted() throws Exception {
        Connection real = openSeparateConnection();
        Connection failingRollback = failing(real, "rollback");
        IllegalStateException workFailure = new IllegalStateException("work failed");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> DatabaseManager.runInTransaction(failingRollback, c -> {
                    insertNote(c, "half done");
                    throw workFailure;
                }));

        assertSame(workFailure, thrown);
        assertTrue(Arrays.stream(thrown.getSuppressed())
                        .anyMatch(s -> s instanceof SQLException && s.getMessage().contains("rollback")),
                "rollback failure should be suppressed on the original exception");
        // The connection was closed instead of switching auto-commit back on, which would commit.
        assertTrue(real.isClosed());
        try (Connection check = openSeparateConnection()) {
            assertEquals(0, countNotes(check));
        }
    }

    @Test
    void boundParametersAreStoredAsPlainTextNotRunAsSql() throws Exception {
        String hostile = "x'); DROP TABLE notes; --";

        await(database.inTransaction(connection -> insertNote(connection, hostile)));

        int exactMatches = await(database.submit(connection -> countNotesWithText(connection, hostile)));
        int alwaysTrueTrick = await(database.submit(connection -> countNotesWithText(connection, "' OR '1'='1")));
        assertEquals(1, exactMatches);
        assertEquals(0, alwaysTrueTrick);
        assertEquals(1, countNotes()); // the table still exists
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

    private Connection openSeparateConnection() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + file);
    }

    private int countNotes() throws Exception {
        return await(database.submit(DatabaseTransactionTest::countNotes));
    }

    private static int countNotes(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM notes");
             ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getInt(1);
        }
    }

    private static int countNotesWithText(Connection connection, String text) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM notes WHERE text = ?")) {
            statement.setString(1, text);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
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

    /** Wraps a real connection so that one method always fails, to simulate driver errors. */
    private static Connection failing(Connection real, String methodName) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals(methodName)) {
                        throw new SQLException(methodName + " failed (simulated)");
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
        SimulatedFatalError() {
            super("simulated fatal error");
        }
    }
}
