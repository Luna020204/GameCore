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
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Another process holding SQLite's write lock makes BEGIN IMMEDIATE fail with SQLITE_BUSY. That
 * must fail only the work, not the whole manager, as long as the connection is confirmed clean.
 */
class DatabaseBusyTest {

    private static final Logger LOGGER = Logger.getLogger(DatabaseBusyTest.class.getName());
    private static final long WAIT_SECONDS = 30;
    // Short, so a test does not wait the manager's full 5 s busy timeout for every locked BEGIN.
    private static final int SHORT_BUSY_MILLIS = 200;

    @TempDir
    Path tempDir;

    private DatabaseManager database;
    private Connection holder;

    @AfterEach
    void cleanUp() throws SQLException {
        if (holder != null) {
            holder.close();
        }
        if (database != null) {
            database.close();
        }
    }

    // --- what sqlite-jdbc 3.49.1.0's own transaction API does (why the manager uses SQL instead) ---

    @Test
    void driverLeavesAutoCommitOffButNoTransactionWhenBeginImmediateIsBusy() throws Exception {
        Path file = createTable();
        holdWriteLock(file);
        try (Connection connection = immediateConnection(file)) {
            SQLException busy = assertThrows(SQLException.class, () -> connection.setAutoCommit(false));
            assertTrue(busy.getMessage().contains("SQLITE_BUSY"), busy.getMessage());

            // The driver's flag says a transaction is open...
            assertFalse(connection.getAutoCommit());
            // ...but SQLite has none: a plain BEGIN still works, so nothing had begun.
            execute(connection, "BEGIN");
            execute(connection, "ROLLBACK");
            // rollback() runs "rollback;", which fails without a transaction.
            SQLException rollback = assertThrows(SQLException.class, connection::rollback);
            assertTrue(rollback.getMessage().contains("no transaction is active"), rollback.getMessage());
        }
    }

    @Test
    void driverRollbackBeginsTheNextTransactionAtOnce() throws Exception {
        Path file = createTable();
        try (Connection connection = immediateConnection(file)) {
            connection.setAutoCommit(false); // BEGIN IMMEDIATE
            connection.rollback();           // "rollback;" then "begin immediate;" again

            SQLException nested = assertThrows(SQLException.class, () -> execute(connection, "BEGIN"));
            assertTrue(nested.getMessage().contains("within a transaction"), nested.getMessage());
            connection.setAutoCommit(true);  // "commit;" ends that empty transaction
            execute(connection, "BEGIN");
            execute(connection, "ROLLBACK");
        }
    }

    // --- the manager ---

    @Test
    void busyBeginFailsOnlyTheWorkAndTheSameManagerWorksAfterTheLockIsReleased() throws Exception {
        Path file = createTable();
        openDatabase(file, UnaryOperator.identity());
        holdWriteLock(file);

        Throwable failure = failureOf(database.inTransaction(c -> insert(c, 1)));

        assertInstanceOf(DatabaseException.class, failure);
        SQLException busy = assertInstanceOf(SQLException.class, failure.getCause());
        assertTrue(busy.getMessage().contains("SQLITE_BUSY"), busy.getMessage());
        assertFalse(database.isFailed(), "a busy BEGIN must not make the manager FAILED");
        // Reads still work while the other process holds the write lock.
        assertEquals(0, (int) await(database.submit(DatabaseBusyTest::count)));

        holder.close();
        holder = null;
        await(database.inTransaction(c -> insert(c, 2)));

        assertFalse(database.isFailed());
        assertEquals(1, countWithSeparateConnection(file));
        assertEquals(1, (int) await(database.submit(DatabaseBusyTest::count)));
    }

    @Test
    void repeatedBusyBeginsNeverMakeTheManagerFailed() throws Exception {
        Path file = createTable();
        openDatabase(file, UnaryOperator.identity());
        holdWriteLock(file);

        for (int i = 0; i < 3; i++) {
            int id = i;
            assertInstanceOf(DatabaseException.class, failureOf(database.inTransaction(c -> insert(c, id))));
            assertFalse(database.isFailed());
        }
        holder.close();
        holder = null;

        await(database.inTransaction(c -> insert(c, 10)));
        assertEquals(1, countWithSeparateConnection(file));
    }

    @Test
    void busyWriteInAutoCommitModeFailsOnlyTheWork() throws Exception {
        Path file = createTable();
        openDatabase(file, UnaryOperator.identity());
        holdWriteLock(file);

        assertInstanceOf(DatabaseException.class, failureOf(database.submit(c -> insert(c, 1))));
        assertFalse(database.isFailed());

        holder.close();
        holder = null;
        await(database.submit(c -> insert(c, 2)));
        assertEquals(1, countWithSeparateConnection(file));
    }

    @Test
    void transactionReallyLeftOpenByAFailedBeginIsRolledBackSafely() throws Exception {
        // BEGIN IMMEDIATE starts the transaction and still reports failure: the transaction is real.
        Path file = createTable();
        openDatabase(file, real -> proxy(real, (method, args) -> {
            if (method.equals("prepareStatement") && "BEGIN IMMEDIATE".equals(args[0])) {
                execute(real, "BEGIN IMMEDIATE"); // succeeds
                throw new SQLException("[SQLITE_BUSY] simulated failure after BEGIN");
            }
            return NOT_HANDLED;
        }));

        Throwable failure = failureOf(database.inTransaction(c -> insert(c, 1)));

        assertInstanceOf(DatabaseException.class, failure);
        assertTrue(failure.getCause().getMessage().contains("simulated failure after BEGIN"));
        assertFalse(database.isFailed(), "the open transaction could be rolled back, so the connection is clean");
        // The rollback released the write lock: another connection can write now.
        try (Connection other = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            insert(other, 5);
        }
        assertEquals(1, countWithSeparateConnection(file));
    }

    @Test
    void stateThatCannotBeCheckedAfterABusyBeginStillFailsClosed() throws Exception {
        Path file = createTable();
        // SQLite's real state cannot be asked: every plain BEGIN fails for an unknown reason.
        openDatabase(file, real -> proxy(real, (method, args) -> {
            if (method.equals("prepareStatement") && "BEGIN".equals(args[0])) {
                throw new SQLException("simulated: cannot prepare");
            }
            return NOT_HANDLED;
        }));
        holdWriteLock(file);

        Throwable failure = failureOf(database.inTransaction(c -> insert(c, 1)));

        assertInstanceOf(DatabaseException.class, failure);
        assertTrue(failure.getCause().getMessage().contains("SQLITE_BUSY"), "the original failure is kept");
        assertTrue(database.isFailed(), "an unconfirmed connection state must still fail closed");
        holder.close();
        holder = null;
        assertEquals(0, countWithSeparateConnection(file));
    }

    @Test
    void openTransactionAfterAFailedBeginThatCannotBeRolledBackFailsClosedAndKeepsBothFailures() throws Exception {
        Path file = createTable();
        // BEGIN IMMEDIATE starts a transaction yet reports failure, and ROLLBACK then fails too.
        openDatabase(file, real -> proxy(real, (method, args) -> {
            if (method.equals("prepareStatement") && "BEGIN IMMEDIATE".equals(args[0])) {
                execute(real, "BEGIN IMMEDIATE");
                throw new SQLException("[SQLITE_BUSY] simulated failure after BEGIN");
            }
            if (method.equals("prepareStatement") && "ROLLBACK".equals(args[0])) {
                throw new SQLException("simulated: ROLLBACK failed");
            }
            return NOT_HANDLED;
        }));

        Throwable failure = failureOf(database.inTransaction(c -> insert(c, 1)));

        assertInstanceOf(DatabaseException.class, failure);
        SQLException busy = assertInstanceOf(SQLException.class, failure.getCause());
        assertTrue(busy.getMessage().contains("SQLITE_BUSY"), "the original failure is reported");
        assertTrue(java.util.Arrays.stream(busy.getSuppressed())
                        .anyMatch(s -> String.valueOf(s.getMessage()).contains("ROLLBACK failed")),
                "the rollback failure is kept as suppressed");
        assertTrue(database.isFailed(), "a transaction that cannot be rolled back must fail closed");
        assertEquals(0, countWithSeparateConnection(file), "closing the connection rolled it back");
    }

    @Test
    void migrationMeetingABusyDatabaseFailsWithoutFailingTheManagerAndRunsLater() throws Exception {
        Path file = tempDir.resolve("gamecore.db");
        openDatabase(file, UnaryOperator.identity());
        Migration v1 = Migration.ofStatements(1, "Create t", "CREATE TABLE t (id INTEGER PRIMARY KEY)");
        holdWriteLock(file);

        Throwable failure = failureOf(new MigrationRunner(java.util.List.of(v1), java.time.Clock.systemUTC(), LOGGER)
                .migrate(database));

        // Refused before V1 could start (the version table's own transaction met the lock first).
        assertTrue(failure instanceof MigrationException || failure instanceof DatabaseException, failure.toString());
        assertTrue(String.valueOf(rootCause(failure).getMessage()).contains("SQLITE_BUSY"), rootCause(failure).toString());
        assertFalse(database.isFailed());
        holder.close();
        holder = null;

        MigrationResult result = await(new MigrationRunner(java.util.List.of(v1), java.time.Clock.systemUTC(), LOGGER)
                .migrate(database));
        assertEquals(java.util.List.of(1), result.appliedVersions());
        assertEquals(0, countWithSeparateConnection(file));
    }

    // --- helpers ---

    private static final Object NOT_HANDLED = new Object();

    @FunctionalInterface
    private interface Override {
        Object invoke(String method, Object[] args) throws Throwable;
    }

    private static Connection proxy(Connection real, Override override) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    Object handled = override.invoke(method.getName(), args);
                    if (handled != NOT_HANDLED) {
                        return handled;
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private Path createTable() throws SQLException {
        Path file = tempDir.resolve("gamecore.db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            execute(c, "PRAGMA journal_mode = WAL");
            execute(c, "CREATE TABLE t (id INTEGER PRIMARY KEY)");
        }
        return file;
    }

    private void openDatabase(Path file, UnaryOperator<Connection> decorator) throws Exception {
        database = new DatabaseManager(file, LOGGER, real -> {
            try {
                execute(real, "PRAGMA busy_timeout = " + SHORT_BUSY_MILLIS);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            return decorator.apply(real);
        });
        await(database.open());
    }

    // Another process writing: holds SQLite's write lock without changing anything.
    private void holdWriteLock(Path file) throws SQLException {
        holder = DriverManager.getConnection("jdbc:sqlite:" + file);
        execute(holder, "BEGIN IMMEDIATE");
    }

    private static Connection immediateConnection(Path file) throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("transaction_mode", "IMMEDIATE");
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file, properties);
        execute(connection, "PRAGMA busy_timeout = " + SHORT_BUSY_MILLIS);
        return connection;
    }

    private static Void insert(Connection connection, int id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO t (id) VALUES (?)")) {
            statement.setInt(1, id);
            statement.executeUpdate();
        }
        return null;
    }

    private static int count(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT count(*) FROM t");
             ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getInt(1);
        }
    }

    private static int countWithSeparateConnection(Path file) throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            return count(c);
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static Throwable failureOf(CompletableFuture<?> future) {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> future.get(WAIT_SECONDS, TimeUnit.SECONDS));
        return e.getCause();
    }
}
