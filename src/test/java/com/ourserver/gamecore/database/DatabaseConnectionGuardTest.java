package com.ourserver.gamecore.database;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import java.util.logging.Logger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review finding M4: database work must not be able to leave a transaction open, because every
 * later write would then sit in that transaction and be lost when the connection closes.
 */
class DatabaseConnectionGuardTest {

    private static final Logger LOGGER = Logger.getLogger(DatabaseConnectionGuardTest.class.getName());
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

    // --- the guard refuses transaction and connection control ---

    static Stream<Arguments> forbiddenConnectionCalls() {
        return Stream.of(
                forbidden("setAutoCommit(false)", c -> c.setAutoCommit(false)),
                forbidden("commit()", Connection::commit),
                forbidden("rollback()", Connection::rollback),
                forbidden("rollback(savepoint)", c -> c.rollback(null)),
                forbidden("setSavepoint()", Connection::setSavepoint),
                forbidden("setSavepoint(name)", c -> c.setSavepoint("s")),
                forbidden("releaseSavepoint", c -> c.releaseSavepoint(null)),
                forbidden("close()", Connection::close),
                forbidden("abort", c -> c.abort(Runnable::run)),
                forbidden("setTransactionIsolation", c -> c.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE)),
                forbidden("setReadOnly", c -> c.setReadOnly(true)),
                forbidden("createStatement()", Connection::createStatement),
                forbidden("prepareCall", c -> c.prepareCall("SELECT 1")),
                forbidden("unwrap", c -> c.unwrap(Connection.class)),
                forbidden("prepareStatement(BEGIN)", c -> c.prepareStatement("BEGIN")),
                forbidden("prepareStatement(commit)", c -> c.prepareStatement(" commit")),
                forbidden("prepareStatement(SAVEPOINT)", c -> c.prepareStatement("SAVEPOINT s")),
                forbidden("prepareStatement(/* */ ROLLBACK)", c -> c.prepareStatement("/* x */ ROLLBACK")),
                // M3 and connection state
                forbidden("two statements", c -> c.prepareStatement("CREATE TABLE a (x); CREATE TABLE b (x)")),
                forbidden("PRAGMA foreign_keys = OFF", c -> c.prepareStatement("PRAGMA foreign_keys = OFF")),
                forbidden("PRAGMA journal_mode(DELETE)", c -> c.prepareStatement("PRAGMA journal_mode(DELETE)")),
                forbidden("PRAGMA locking_mode", c -> c.prepareStatement("PRAGMA locking_mode = EXCLUSIVE")),
                forbidden("ATTACH", c -> c.prepareStatement("ATTACH DATABASE 'other.db' AS other")),
                forbidden("DETACH", c -> c.prepareStatement("DETACH DATABASE main")),
                forbidden("VACUUM", c -> c.prepareStatement("VACUUM")),
                forbidden("load_extension()", c -> c.prepareStatement("SELECT load_extension('anything')")),
                // Other JDBC paths back to the real connection or to SQL text
                forbidden("statement.getConnection().commit()", c -> {
                    try (PreparedStatement s = c.prepareStatement("SELECT 1")) {
                        s.getConnection().commit();
                    }
                }),
                forbidden("resultSet.getStatement().getConnection().setAutoCommit(false)", c -> {
                    try (PreparedStatement s = c.prepareStatement("SELECT 1"); ResultSet r = s.executeQuery()) {
                        r.getStatement().getConnection().setAutoCommit(false);
                    }
                }),
                forbidden("metaData.getConnection().rollback()", c -> c.getMetaData().getConnection().rollback()),
                forbidden("preparedStatement.execute(\"BEGIN\")", c -> {
                    try (PreparedStatement s = c.prepareStatement("SELECT 1")) {
                        s.execute("BEGIN");
                    }
                }),
                forbidden("preparedStatement.addBatch(\"COMMIT\")", c -> {
                    try (PreparedStatement s = c.prepareStatement("SELECT 1")) {
                        s.addBatch("COMMIT");
                    }
                }),
                forbidden("statement.unwrap", c -> {
                    try (PreparedStatement s = c.prepareStatement("SELECT 1")) {
                        s.unwrap(PreparedStatement.class);
                    }
                }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("forbiddenConnectionCalls")
    void forbiddenCallIsRefusedAndTheConnectionStaysUsable(String description, SqlConsumer call) throws Exception {
        openDatabase();

        Throwable failure = failureOf(database.submit(connection -> {
            insertNote(connection, "written before the forbidden call");
            call.accept(connection);
            return null;
        }));

        assertInstanceOf(IllegalStateException.class, failure, description);
        assertFalse(database.isFailed());
        // A plain submit() is auto-commit, so the first insert is committed on its own.
        await(database.inTransaction(connection -> insertNote(connection, "transaction after")));
        assertEquals(2, countNotesFromAnotherConnection());
    }

    @Test
    void allowedReadOnlyPragmasWorkAndRefusedOnesChangeNothing() throws Exception {
        openDatabase();

        failureOf(database.submit(connection -> {
            connection.prepareStatement("PRAGMA foreign_keys = OFF").execute();
            return null;
        }));
        String foreignKeys = await(database.submit(connection -> queryString(connection, "PRAGMA foreign_keys")));
        String journalMode = await(database.submit(connection -> queryString(connection, "PRAGMA journal_mode")));
        String firstColumn = await(database.submit(connection -> queryString(connection, "PRAGMA table_info(notes)")));
        String tableBTwoStatements = await(database.submit(connection -> queryString(connection,
                "SELECT COUNT(*) FROM sqlite_master WHERE name = 'b'")));

        assertEquals("1", foreignKeys, "still on: the refused PRAGMA never ran");
        assertEquals("wal", journalMode);
        assertEquals("0", firstColumn, "table_info returns the first column's cid");
        assertEquals("0", tableBTwoStatements);
    }

    @Test
    void vacuumIntoIsRefusedAndWritesNoFile() throws Exception {
        openDatabase();
        Path copy = tempDir.resolve("outside-copy.db");

        Throwable failure = failureOf(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("VACUUM INTO ?")) {
                statement.setString(1, copy.toString());
                statement.execute();
            }
            return null;
        }));

        assertInstanceOf(IllegalStateException.class, failure);
        assertFalse(java.nio.file.Files.exists(copy));
    }

    @Test
    void extensionLoadingIsOffByDefaultInTheBundledDriver() throws Exception {
        // Checked without the guard, on a plain sqlite-jdbc 3.49.1.0 connection: SQLite itself refuses.
        try (Connection plain = DriverManager.getConnection("jdbc:sqlite:" + tempDir.resolve("plain.db"));
             PreparedStatement statement = plain.prepareStatement("SELECT load_extension('gamecore-no-such-extension')")) {
            SQLException e = assertThrows(SQLException.class, statement::executeQuery);
            assertTrue(String.valueOf(e.getMessage()).contains("not authorized"), e.getMessage());
        }
    }

    @Test
    void extensionLoadingIsOffOnTheManagersOwnConnection() throws Exception {
        openDatabase();

        // submitInternal() skips the guard, so this reaches SQLite and shows the connection's own setting.
        Throwable failure = failureOf(database.submitInternal(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT load_extension('gamecore-no-such-extension')")) {
                return statement.executeQuery().next();
            }
        }));

        assertInstanceOf(DatabaseException.class, failure);
        assertTrue(String.valueOf(failure.getCause().getMessage()).contains("not authorized"),
                failure.getCause().getMessage());
        assertFalse(database.isFailed());
    }

    @Test
    void wrappersDoNotAdmitToWrappingAnything() throws Exception {
        openDatabase();

        boolean wraps = await(database.submit(connection -> connection.isWrapperFor(Connection.class)));

        assertFalse(wraps);
    }

    @Test
    void connectionKeptAfterTheWorkReturnsCannotBeUsed() throws Exception {
        openDatabase();
        AtomicReference<Connection> kept = new AtomicReference<>();
        AtomicReference<PreparedStatement> keptStatement = new AtomicReference<>();

        await(database.submit(connection -> {
            kept.set(connection);
            keptStatement.set(connection.prepareStatement("SELECT 1"));
            return null;
        }));

        assertThrows(IllegalStateException.class, () -> kept.get().prepareStatement("SELECT 1"));
        assertThrows(IllegalStateException.class, () -> keptStatement.get().executeQuery());
    }

    @Test
    void transactionWorkAlsoGetsAGuardedConnection() throws Exception {
        openDatabase();

        Throwable failure = failureOf(database.inTransaction(connection -> {
            insertNote(connection, "rolled back with the transaction");
            connection.commit();
            return null;
        }));

        assertInstanceOf(IllegalStateException.class, failure);
        assertEquals(0, countNotesFromAnotherConnection());
        await(database.inTransaction(connection -> insertNote(connection, "next transaction")));
        assertEquals(1, countNotesFromAnotherConnection());
    }

    // --- M4a and M4b regressions: later writes are not swallowed ---

    @Test
    void m4aTurningAutoCommitOffIsRefusedAndLaterWritesAreKept() throws Exception {
        openDatabase();

        failureOf(database.submit(connection -> {
            connection.setAutoCommit(false);
            return insertNote(connection, "never written");
        }));
        await(database.submit(connection -> insertNote(connection, "later plain write")));
        await(database.inTransaction(connection -> insertNote(connection, "later transaction")));

        assertEquals(2, countNotesFromAnotherConnection(), "visible to others while the database is open");
        assertTrue(database.close(Duration.ofSeconds(WAIT_SECONDS)));
        database = null;
        assertEquals(2, countNotesFromAnotherConnection(), "still there after closing");
    }

    @Test
    void m4bBeginWithSqlIsRefusedAndLaterWritesAreKept() throws Exception {
        openDatabase();

        failureOf(database.submit(connection -> {
            execute(connection, "BEGIN");
            return insertNote(connection, "never written");
        }));
        await(database.submit(connection -> insertNote(connection, "later plain write")));
        await(database.inTransaction(connection -> insertNote(connection, "later transaction")));

        assertTrue(database.close(Duration.ofSeconds(WAIT_SECONDS)));
        database = null;
        assertEquals(2, countNotesFromAnotherConnection());
    }

    // --- the after-work check, for anything that gets past the guard ---
    // submitInternal() hands out the real connection, so it can leave a transaction open.

    @Test
    void leftoverAutoCommitOffIsRolledBackAndReportedAsAFailure() throws Exception {
        openDatabase();

        Throwable failure = failureOf(database.submitInternal(connection -> {
            connection.setAutoCommit(false);
            insertNote(connection, "left uncommitted");
            return "work returned normally";
        }));

        assertInstanceOf(IllegalStateException.class, failure);
        assertTrue(failure.getMessage().contains("rolled back"), failure.getMessage());
        assertFalse(database.isFailed());
        assertTrue(await(database.submit(Connection::getAutoCommit)));
        await(database.submit(connection -> insertNote(connection, "next write")));
        assertEquals(1, countNotesFromAnotherConnection());
    }

    @Test
    void leftoverTransactionBegunWithSqlIsRolledBackAndReportedAsAFailure() throws Exception {
        openDatabase();

        Throwable failure = failureOf(database.submitInternal(connection -> {
            execute(connection, "BEGIN");
            return insertNote(connection, "left uncommitted");
        }));

        assertInstanceOf(IllegalStateException.class, failure);
        assertFalse(database.isFailed());
        await(database.inTransaction(connection -> insertNote(connection, "next transaction")));
        assertEquals(1, countNotesFromAnotherConnection());
    }

    @Test
    void leftoverTransactionAfterAFailureIsAddedToThatFailure() throws Exception {
        openDatabase();
        IllegalArgumentException workFailure = new IllegalArgumentException("work failed");

        Throwable failure = failureOf(database.submitInternal(connection -> {
            connection.setAutoCommit(false);
            insertNote(connection, "left uncommitted");
            throw workFailure;
        }));

        assertEquals(workFailure, failure, "the work's own failure is what the caller sees");
        assertTrue(Arrays.stream(workFailure.getSuppressed()).anyMatch(s -> s instanceof IllegalStateException));
        assertEquals(0, countNotesFromAnotherConnection());
    }

    @Test
    void leftoverThatCannotBeRolledBackMakesTheManagerFailed() throws Exception {
        openDatabase(real -> failingRollback(real));

        Throwable failure = failureOf(database.submitInternal(connection -> {
            connection.setAutoCommit(false);
            return insertNote(connection, "left uncommitted");
        }));

        assertInstanceOf(DatabaseException.class, failure);
        assertTrue(database.isFailed(), "recovery was uncertain, so the manager fails closed");
        assertInstanceOf(IllegalStateException.class, failureOf(database.submit(connection -> 1)));
        assertEquals(0, countNotesFromAnotherConnection(), "the connection was closed, so SQLite rolled back");
    }

    @Test
    void uncertainStateAfterAFailedWorkKeepsTheWorksOwnFailure() throws Exception {
        openDatabase();
        IllegalArgumentException workFailure = new IllegalArgumentException("work failed");

        Throwable failure = failureOf(database.submitInternal(connection -> {
            connection.close(); // the after-work check can no longer confirm anything
            throw workFailure;
        }));

        assertEquals(workFailure, failure, "the caller still sees the work's own failure");
        assertTrue(Arrays.stream(workFailure.getSuppressed()).anyMatch(s -> s instanceof DatabaseException),
                "the failed check is attached, not lost");
        assertTrue(database.isFailed());
    }

    @Test
    void connectionClosedByTheWorkMakesTheManagerFailed() throws Exception {
        openDatabase();

        Throwable failure = failureOf(database.submitInternal(connection -> {
            connection.close();
            return "work returned normally";
        }));

        assertInstanceOf(DatabaseException.class, failure);
        assertTrue(database.isFailed());
    }

    // --- helpers ---

    @FunctionalInterface
    interface SqlConsumer {
        void accept(Connection connection) throws SQLException;
    }

    private static Arguments forbidden(String description, SqlConsumer call) {
        return Arguments.of(description, call);
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static Throwable failureOf(CompletableFuture<?> future) {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> future.get(WAIT_SECONDS, TimeUnit.SECONDS));
        return e.getCause();
    }

    private int countNotesFromAnotherConnection() throws SQLException {
        try (Connection other = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            execute(other, "PRAGMA busy_timeout = 0");
            try (PreparedStatement statement = other.prepareStatement("SELECT COUNT(*) FROM notes");
                 ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }
    }

    private static String queryString(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            return result.next() ? result.getString(1) : null;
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

    /** A real connection whose rollback always fails, so leftover work cannot be undone. */
    private static Connection failingRollback(Connection real) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("rollback")) {
                        throw new SQLException("rollback failed (simulated)");
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
