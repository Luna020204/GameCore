package com.ourserver.gamecore.database;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * sqlite-jdbc 3.49.1.0 runs {@code commit;} or {@code rollback;} and then, inside the same
 * {@code commit()} / {@code rollback()} call, {@code begin immediate;} to start the next
 * transaction. The driver-level tests record what happens when that second step fails: a
 * committed transaction reported as failed. That is why {@link DatabaseManager} controls its
 * transactions with SQL instead; the manager-level tests check it no longer has the problem.
 *
 * <p>Timing: a test subclass of the driver's connection overrides {@code transactionPrefix()},
 * which the driver calls right after {@code commit;} / {@code rollback;} and right before the
 * automatic {@code begin immediate;}. At that point another connection takes the write lock, so
 * the automatic BEGIN really meets SQLITE_BUSY. The lock contention is real; only its timing is
 * forced.
 */
class DatabaseCommitRestartTest {

    private static final Logger LOGGER = Logger.getLogger(DatabaseCommitRestartTest.class.getName());
    private static final long WAIT_SECONDS = 30;
    private static final int SHORT_BUSY_MILLIS = 200;

    @TempDir
    Path tempDir;

    private Path file;
    private Connection holder;
    private DatabaseManager database;

    @AfterEach
    void cleanUp() throws SQLException {
        if (holder != null) {
            holder.close();
        }
        if (database != null) {
            database.close();
        }
    }

    // ===== driver level =====

    @Test
    void caseB_driverCommitSucceedsThenItsAutomaticBeginIsBusy() throws Exception {
        createTable("WAL");
        try (Connection connection = lockStealing()) {
            connection.setAutoCommit(false);
            insert(connection, 1);
            stealLockAtNextAutomaticBegin(connection);

            SQLException thrown = assertThrows(SQLException.class, connection::commit);

            assertTrue(thrown.getMessage().contains("SQLITE_BUSY"), thrown.getMessage());
            assertEquals(1, countWithSeparateConnection(), "the row IS committed although commit() threw");
            assertFalse(connection.getAutoCommit(), "the driver still says a transaction is open");
            assertFalse(transactionReallyOpen(connection), "but SQLite has none");
            SQLException rollback = assertThrows(SQLException.class, connection::rollback);
            assertTrue(rollback.getMessage().contains("no transaction is active"), rollback.getMessage());
        }
    }

    @Test
    void caseC_driverRollbackSucceedsThenItsAutomaticBeginIsBusy() throws Exception {
        createTable("WAL");
        try (Connection connection = lockStealing()) {
            connection.setAutoCommit(false);
            insert(connection, 1);
            stealLockAtNextAutomaticBegin(connection);

            SQLException thrown = assertThrows(SQLException.class, connection::rollback);

            assertTrue(thrown.getMessage().contains("SQLITE_BUSY"), thrown.getMessage());
            assertEquals(0, countWithSeparateConnection(), "the rollback itself worked");
            assertFalse(connection.getAutoCommit(), "the driver still says a transaction is open");
            assertFalse(transactionReallyOpen(connection), "but SQLite has none");
        }
    }

    @Test
    void caseA_driverCommitItselfIsBusyInRollbackJournalMode() throws Exception {
        // Only reproducible without WAL: a reader's SHARED lock blocks the EXCLUSIVE lock COMMIT needs.
        createTable("DELETE");
        Connection reader = DriverManager.getConnection("jdbc:sqlite:" + file);
        execute(reader, "BEGIN");
        count(reader); // takes the SHARED lock and keeps it while the read transaction is open
        try (Connection connection = lockStealing()) {
            connection.setAutoCommit(false);
            insert(connection, 1);

            SQLException thrown = assertThrows(SQLException.class, connection::commit);

            assertTrue(thrown.getMessage().contains("SQLITE_BUSY"), thrown.getMessage());
            assertFalse(connection.getAutoCommit());
            assertTrue(transactionReallyOpen(connection), "a busy COMMIT leaves the transaction open: flag and state agree");
            execute(reader, "ROLLBACK");
            reader.close();
            // The writer still holds its pending lock until it rolls back; only then can others read.
            connection.rollback();
            connection.setAutoCommit(true);
            assertEquals(0, countWithSeparateConnection(), "nothing was committed");
        }
    }

    @Test
    void caseA_inWalModeAReaderDoesNotMakeCommitBusy() throws Exception {
        createTable("WAL");
        try (Connection reader = DriverManager.getConnection("jdbc:sqlite:" + file);
             Connection connection = lockStealing()) {
            execute(reader, "BEGIN");
            count(reader);
            connection.setAutoCommit(false);
            insert(connection, 1);

            connection.commit(); // no SQLITE_BUSY: WAL writers do not wait for readers
            connection.setAutoCommit(true);

            execute(reader, "ROLLBACK");
            assertEquals(1, countWithSeparateConnection());
        }
    }

    @Test
    void caseD_commitFailuresAAndBLookTheSameToTheCaller() throws Exception {
        createTable("WAL");
        SQLException afterCommit;
        try (Connection connection = lockStealing()) {
            connection.setAutoCommit(false);
            insert(connection, 1);
            stealLockAtNextAutomaticBegin(connection);
            afterCommit = assertThrows(SQLException.class, connection::commit);
        }
        holder.close();
        holder = null;

        Path other = tempDir.resolve("journal.db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + other)) {
            execute(c, "CREATE TABLE t (id INTEGER PRIMARY KEY)");
        }
        SQLException commitItself;
        try (Connection reader = DriverManager.getConnection("jdbc:sqlite:" + other)) {
            execute(reader, "BEGIN");
            count(reader);
            try (Connection connection = lockStealing(other)) {
                connection.setAutoCommit(false);
                insert(connection, 1);
                commitItself = assertThrows(SQLException.class, connection::commit);
                execute(reader, "ROLLBACK");
                connection.rollback();
                connection.setAutoCommit(true);
            }
        }

        // Same exception type, same error code, same message: committed (B) or not (A) cannot be
        // told apart from what commit() throws.
        assertEquals(commitItself.getClass(), afterCommit.getClass());
        assertEquals(commitItself.getErrorCode(), afterCommit.getErrorCode());
        assertEquals(commitItself.getMessage(), afterCommit.getMessage());
    }

    // ===== feasibility of option 2: SQL transaction control, driver flag left on auto-commit =====

    @Test
    void option2_sqlCommitHasNoAutomaticBeginAndFlagAndStateStayInStep() throws Exception {
        createTable("WAL");
        try (Connection connection = lockStealing()) {
            execute(connection, "BEGIN IMMEDIATE");
            insert(connection, 1); // the driver's per-statement auto-commit sees the open transaction and leaves it
            assertTrue(connection.getAutoCommit());
            assertTrue(transactionReallyOpen(connection));
            assertEquals(0, countWithSeparateConnection(), "not visible before COMMIT");
            stealLockAtNextAutomaticBegin(connection); // would fire if anything started an automatic BEGIN

            execute(connection, "COMMIT");

            assertEquals(1, countWithSeparateConnection());
            assertFalse(transactionReallyOpen(connection));
            assertEquals(null, holder, "no automatic BEGIN ran, so the hook never fired");
        }
    }

    @Test
    void option2_sqlRollbackHasNoAutomaticBegin() throws Exception {
        createTable("WAL");
        try (Connection connection = lockStealing()) {
            execute(connection, "BEGIN IMMEDIATE");
            insert(connection, 1);
            stealLockAtNextAutomaticBegin(connection);

            execute(connection, "ROLLBACK");

            assertEquals(0, countWithSeparateConnection());
            assertFalse(transactionReallyOpen(connection));
            assertEquals(null, holder);
        }
    }

    @Test
    void option2_busyBeginLeavesNothingToRepair() throws Exception {
        createTable("WAL");
        holder = DriverManager.getConnection("jdbc:sqlite:" + file);
        execute(holder, "BEGIN IMMEDIATE");
        try (Connection connection = lockStealing()) {
            SQLException busy = assertThrows(SQLException.class, () -> execute(connection, "BEGIN IMMEDIATE"));

            assertTrue(busy.getMessage().contains("SQLITE_BUSY"), busy.getMessage());
            assertTrue(connection.getAutoCommit());
            assertFalse(transactionReallyOpen(connection));
        }
    }

    @Test
    void option2_busyCommitKeepsTheTransactionOpenSoItCanBeRolledBack() throws Exception {
        // Rollback-journal mode only, as above: a reader blocks COMMIT.
        createTable("DELETE");
        Connection reader = DriverManager.getConnection("jdbc:sqlite:" + file);
        execute(reader, "BEGIN");
        count(reader);
        try (Connection connection = lockStealing()) {
            execute(connection, "BEGIN IMMEDIATE");
            insert(connection, 1);

            SQLException busy = assertThrows(SQLException.class, () -> execute(connection, "COMMIT"));

            assertTrue(busy.getMessage().contains("SQLITE_BUSY"), busy.getMessage());
            // A failed COMMIT statement means "not committed", and SQLite says whether the
            // transaction is still open; here it is, so it can be rolled back.
            assertTrue(transactionReallyOpen(connection));
            execute(reader, "ROLLBACK");
            reader.close();
            execute(connection, "ROLLBACK");
            assertFalse(transactionReallyOpen(connection));
            assertEquals(0, countWithSeparateConnection());
        }
    }

    // ===== DatabaseManager =====

    @Test
    void caseB_managerCommitIsNeverFollowedByAnAutomaticBeginAndReportsSuccess() throws Exception {
        createTable("WAL");
        Connection[] opened = new Connection[1];
        openDatabase(opened);

        // Armed: if anything started the driver's automatic BEGIN after COMMIT, it would meet the lock.
        String result = await(database.inTransaction(c -> {
            insert(c, 1);
            stealLockAtNextAutomaticBegin(opened[0]);
            return "done";
        }));

        assertEquals("done", result);
        assertEquals(null, holder, "no automatic BEGIN ran after COMMIT");
        assertEquals(1, countWithSeparateConnection());
        assertFalse(database.isFailed());
        await(database.inTransaction(c -> insert(c, 2)));
        assertEquals(2, countWithSeparateConnection());
    }

    @Test
    void caseB_lockTakenByAnotherProcessRightAfterCommitDoesNotTurnSuccessIntoFailure() throws Exception {
        createTable("WAL");
        database = new DatabaseManager(file, LOGGER, this::takeLockRightAfterCommit);
        await(database.open());

        String result = await(database.inTransaction(c -> {
            insert(c, 1);
            return "done";
        }));

        assertEquals("done", result);
        assertTrue(holder != null, "the other process did take the write lock right after COMMIT");
        assertEquals(1, countWithSeparateConnection());
        assertFalse(database.isFailed());
        holder.close();
        holder = null;
        await(database.inTransaction(c -> insert(c, 2)));
        assertEquals(2, countWithSeparateConnection());
    }

    @Test
    void caseC_managerRollbackIsNeverFollowedByAnAutomaticBeginAndStaysUsable() throws Exception {
        createTable("WAL");
        Connection[] opened = new Connection[1];
        openDatabase(opened);
        IllegalStateException workFailure = new IllegalStateException("work failed");

        Throwable failure = failureOf(database.inTransaction(c -> {
            insert(c, 1);
            stealLockAtNextAutomaticBegin(opened[0]);
            throw workFailure;
        }));

        assertEquals(workFailure, failure);
        assertEquals(0, failure.getSuppressed().length, "the rollback had nothing to report");
        assertEquals(null, holder, "no automatic BEGIN ran after ROLLBACK");
        assertEquals(0, countWithSeparateConnection());
        assertFalse(database.isFailed());
        await(database.inTransaction(c -> insert(c, 2)));
        assertEquals(1, countWithSeparateConnection());
    }

    @Test
    void caseA_managerCommitThatFailsWhileTheTransactionIsOpenRollsBackAndStaysUsable() throws Exception {
        // Simulated: WAL makes a real busy COMMIT unreachable here. COMMIT fails without running,
        // which is what a busy COMMIT does: the transaction stays open.
        createTable("WAL");
        boolean[] failNextCommit = {false};
        database = new DatabaseManager(file, LOGGER, real -> failingCommit(real, failNextCommit, false));
        await(database.open());

        Throwable failure = failureOf(database.inTransaction(c -> {
            insert(c, 1);
            failNextCommit[0] = true;
            return null;
        }));

        assertInstanceOf(DatabaseException.class, failure);
        SQLException commitFailure = assertInstanceOf(SQLException.class, failure.getCause());
        assertFalse(commitFailure instanceof CommitOutcomeUnknownException, "SQLite still held it: not committed");
        assertTrue(commitFailure.getMessage().contains("simulated busy COMMIT"), "the COMMIT error is kept");
        assertEquals(0, countWithSeparateConnection(), "nothing was committed");
        assertFalse(database.isFailed(), "the still-open transaction was rolled back");
        await(database.inTransaction(c -> insert(c, 2)));
        assertEquals(1, countWithSeparateConnection());
    }

    @Test
    void migrationWhoseCommitFailsLeavesNeitherTheTableNorTheVersionAndRunsAgainLater() throws Exception {
        file = tempDir.resolve("gamecore.db");
        boolean[] failNextCommit = {false};
        int[] runs = {0};
        database = new DatabaseManager(file, LOGGER, real -> failingCommit(real, failNextCommit, false));
        await(database.open());
        await(new MigrationRunner(java.util.List.of(), java.time.Clock.systemUTC(), LOGGER).migrate(database));
        Migration v1 = new Migration(1, "Create t", connection -> {
            try (PreparedStatement create = connection.prepareStatement("CREATE TABLE t (id INTEGER PRIMARY KEY)")) {
                create.execute();
            }
            // The first time only, the COMMIT of this migration and its version row fails.
            failNextCommit[0] = runs[0]++ == 0;
            return null;
        });

        Throwable failure = failureOf(new MigrationRunner(java.util.List.of(v1), java.time.Clock.systemUTC(), LOGGER)
                .migrate(database));

        assertInstanceOf(MigrationException.class, failure);
        assertFalse(database.isFailed());
        try (Connection check = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            assertEquals(0, countRows(check, "SELECT count(*) FROM sqlite_master WHERE name = 't'"), "no table");
            assertEquals(0, countRows(check, "SELECT count(*) FROM schema_version"), "no version row");
        }

        MigrationResult again = await(new MigrationRunner(java.util.List.of(v1), java.time.Clock.systemUTC(), LOGGER)
                .migrate(database));
        assertEquals(java.util.List.of(1), again.appliedVersions());
        try (Connection check = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            assertEquals(1, countRows(check, "SELECT count(*) FROM sqlite_master WHERE name = 't'"));
            assertEquals(1, countRows(check, "SELECT count(*) FROM schema_version"));
        }
    }

    @Test
    void commitOutcomeThatCannotBeProvenFailsTheManagerClosed() throws Exception {
        // COMMIT reports an error after SQLite ended the transaction. Here it really committed first:
        // the manager must not guess either way.
        createTable("WAL");
        boolean[] failNextCommit = {false};
        database = new DatabaseManager(file, LOGGER, real -> failingCommit(real, failNextCommit, true));
        await(database.open());

        Throwable failure = failureOf(database.inTransaction(c -> {
            insert(c, 1);
            failNextCommit[0] = true;
            return null;
        }));

        assertInstanceOf(DatabaseException.class, failure);
        CommitOutcomeUnknownException unknown = assertInstanceOf(CommitOutcomeUnknownException.class, failure.getCause());
        assertTrue(unknown.getCause().getMessage().contains("simulated busy COMMIT"), "the COMMIT error is kept");
        assertTrue(database.isFailed(), "an unknown commit outcome fails closed");
        assertEquals(1, countWithSeparateConnection(), "it had in fact committed: guessing 'not committed' would be wrong");
    }

    // ===== helpers =====

    // sqlite-jdbc is only on the test runtime classpath (build.gradle.kts), so this subclass of its
    // connection is compiled when the tests run instead of being written as a normal test class.
    // The real driver connection, with one hook: the Runnable runs inside commit() / rollback(),
    // after "commit;" / "rollback;" and right before the automatic "begin immediate;".
    private static final String LOCK_STEALING_SOURCE = """
            package gc003probe;

            public class LockStealingConnection extends org.sqlite.jdbc4.JDBC4Connection {
                private Runnable beforeNextAutomaticBegin;

                public LockStealingConnection(String url, String file, java.util.Properties properties)
                        throws java.sql.SQLException {
                    super(url, file, properties);
                }

                public void beforeNextAutomaticBegin(Runnable hook) {
                    beforeNextAutomaticBegin = hook;
                }

                @Override
                protected String transactionPrefix() {
                    Runnable hook = beforeNextAutomaticBegin;
                    beforeNextAutomaticBegin = null;
                    if (hook != null) {
                        hook.run();
                    }
                    return super.transactionPrefix();
                }
            }
            """;

    private static Constructor<?> lockStealingConstructor;
    private static Method armLockStealing;

    private static synchronized void compileLockStealingConnection(Path outputDir) throws Exception {
        if (lockStealingConstructor != null) {
            return;
        }
        Class<?> driverConnection = Class.forName("org.sqlite.jdbc4.JDBC4Connection");
        String driverJar = new File(driverConnection.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
        Path source = outputDir.resolve("gc003probe/LockStealingConnection.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, LOCK_STEALING_SOURCE);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int result = compiler.run(null, null, null, "-classpath", driverJar, "-d", outputDir.toString(), source.toString());
        assertEquals(0, result, "compiling the test connection failed");
        URLClassLoader loader = new URLClassLoader(new URL[] {outputDir.toUri().toURL()},
                DatabaseCommitRestartTest.class.getClassLoader());
        Class<?> type = loader.loadClass("gc003probe.LockStealingConnection");
        lockStealingConstructor = type.getConstructor(String.class, String.class, Properties.class);
        armLockStealing = type.getMethod("beforeNextAutomaticBegin", Runnable.class);
    }

    // Arms the hook: right after the next "commit;" / "rollback;", another connection takes the write lock.
    private void stealLockAtNextAutomaticBegin(Connection connection) {
        Runnable takeWriteLock = () -> {
            try {
                holder = DriverManager.getConnection("jdbc:sqlite:" + file);
                execute(holder, "BEGIN IMMEDIATE");
            } catch (SQLException e) {
                throw new IllegalStateException("could not take the write lock", e);
            }
        };
        try {
            armLockStealing.invoke(connection, takeWriteLock);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Properties immediateMode() {
        Properties properties = new Properties();
        properties.setProperty("transaction_mode", "IMMEDIATE");
        return properties;
    }

    private Connection lockStealing() throws Exception {
        return lockStealing(file);
    }

    private Connection lockStealing(Path path) throws Exception {
        compileLockStealingConnection(Files.createDirectories(tempDir.resolve("classes")));
        Connection connection = (Connection) lockStealingConstructor.newInstance(
                "jdbc:sqlite:" + path, path.toString(), immediateMode());
        execute(connection, "PRAGMA busy_timeout = " + SHORT_BUSY_MILLIS);
        return connection;
    }

    // The manager opens its own connection; for these tests it is swapped for a LockStealingConnection
    // set up the way the manager sets up its own (WAL, foreign keys, short busy timeout).
    private void openDatabase(Connection[] opened) throws Exception {
        database = new DatabaseManager(file, LOGGER, real -> {
            try {
                real.close();
                Connection connection = lockStealing();
                execute(connection, "PRAGMA foreign_keys = ON");
                opened[0] = connection;
                return connection;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        await(database.open());
    }

    // The manager's next COMMIT fails. With runItFirst it really commits before reporting the error.
    private static Connection failingCommit(Connection real, boolean[] failNextCommit, boolean runItFirst) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("prepareStatement") && "COMMIT".equals(args[0]) && failNextCommit[0]) {
                        failNextCommit[0] = false;
                        if (runItFirst) {
                            execute(real, "COMMIT");
                        }
                        throw new SQLException("[SQLITE_BUSY] simulated busy COMMIT");
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    // Another process takes the write lock as soon as the manager's COMMIT has run, before the
    // manager does anything else with the connection.
    private Connection takeLockRightAfterCommit(Connection real) {
        boolean[] committed = {false};
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("prepareStatement")) {
                        if (committed[0]) {
                            committed[0] = false; // once, after the first COMMIT only
                            holder = DriverManager.getConnection("jdbc:sqlite:" + file);
                            execute(holder, "BEGIN IMMEDIATE");
                        }
                        if ("COMMIT".equals(args[0]) && holder == null) {
                            committed[0] = true;
                        }
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private void createTable(String journalMode) throws SQLException {
        file = tempDir.resolve("gamecore.db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            execute(c, "PRAGMA journal_mode = " + journalMode);
            execute(c, "CREATE TABLE t (id INTEGER PRIMARY KEY)");
        }
    }

    // Asks SQLite, not the driver's flag: a plain BEGIN fails inside a transaction.
    private static boolean transactionReallyOpen(Connection connection) throws SQLException {
        try {
            execute(connection, "BEGIN");
        } catch (SQLException e) {
            if (e.getMessage().contains("within a transaction")) {
                return true;
            }
            throw e;
        }
        execute(connection, "ROLLBACK");
        return false;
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

    private static int countRows(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getInt(1);
        }
    }

    private int countWithSeparateConnection() throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            return count(c);
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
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
