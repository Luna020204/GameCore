package com.ourserver.gamecore.database;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Owns the SQLite connection and the single thread that is allowed to use it.
 *
 * <p>All database work goes through {@link #submit(SqlWork)}, which queues it on the
 * {@value #THREAD_NAME} thread and returns a future. Running everything on one thread keeps
 * the connection out of reach of the server's main thread and means two pieces of work never
 * use the connection at the same time.
 *
 * <p>This class has no Paper dependency, so it can be tested with plain JUnit.
 *
 * <p>Lifecycle: construct, {@link #open()}, submit work, then {@link #close(Duration)}.
 *
 * <p><b>Fail-closed:</b> if a JVM {@link Error} (for example {@code OutOfMemoryError}) is thrown
 * by database work, or during a rollback, the manager becomes FAILED for good. Queued work is
 * cancelled, new work is refused, and the connection is closed so it is never reused in an
 * unknown state. SQLite rolls back any transaction left open. Only a server restart recovers.
 */
public final class DatabaseManager implements AutoCloseable {

    static final String THREAD_NAME = "GameCore-DB";
    static final String FORCE_CLOSE_THREAD_NAME = "GameCore-DB-close";
    static final long FORCE_CLOSE_WAIT_MILLIS = 1_000;

    private static final Duration DEFAULT_CLOSE_TIMEOUT = Duration.ofSeconds(10);

    private final Path file;
    private final Logger logger;
    private final UnaryOperator<Connection> connectionDecorator;
    private final ExecutorService executor;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean forcedCloseStarted = new AtomicBoolean();
    // Set once, to the Error that made the manager FAILED.
    private final AtomicReference<Throwable> fatalError = new AtomicReference<>();
    // Completes when the connection is confirmed closed; fails if closing it threw.
    private final CompletableFuture<Void> connectionClosed = new CompletableFuture<>();

    private volatile Thread databaseThread;
    // Used only on the database thread, except by the forced close after a timeout.
    private volatile Connection connection;

    public DatabaseManager(Path file, Logger logger) {
        this(file, logger, UnaryOperator.identity());
    }

    // Package-private so tests can wrap the connection, for example to make rollback fail.
    DatabaseManager(Path file, Logger logger, UnaryOperator<Connection> connectionDecorator) {
        this.file = Objects.requireNonNull(file, "file").toAbsolutePath();
        this.logger = Objects.requireNonNull(logger, "logger");
        this.connectionDecorator = Objects.requireNonNull(connectionDecorator, "connectionDecorator");
        this.executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, THREAD_NAME);
            // Daemon so a missed close() cannot keep the JVM alive. close() is what waits for queued work.
            thread.setDaemon(true);
            databaseThread = thread;
            return thread;
        });
    }

    /**
     * Opens the database file on the database thread, creating it and its folder if needed.
     * The returned future fails with {@link DatabaseException} if the file cannot be opened.
     */
    public CompletableFuture<Void> open() {
        return enqueue(() -> {
            if (connection != null) {
                throw new IllegalStateException("Database is already open");
            }
            createParentDirectory();
            Properties properties = new Properties();
            // Transactions start with BEGIN IMMEDIATE, which takes the write lock up front
            // instead of failing halfway through if another process is writing.
            properties.setProperty("transaction_mode", "IMMEDIATE");
            try {
                Connection opened = DriverManager.getConnection("jdbc:sqlite:" + file, properties);
                try {
                    configure(opened);
                } catch (SQLException e) {
                    closeQuietly(opened);
                    throw e;
                }
                connection = connectionDecorator.apply(opened);
            } catch (SQLException e) {
                throw new DatabaseException("Could not open database " + file, e);
            }
            logger.info("Opened SQLite database " + file);
            return null;
        });
    }

    /**
     * Queues work to run on the database thread.
     *
     * <p>The work receives a guarded connection (see {@link ConnectionGuard}): it can prepare and
     * run statements, but cannot control transactions, close the connection, use plain
     * {@code Statement}s or keep the connection after it returns. Writes of more than one
     * statement belong in {@link #inTransaction(SqlWork)}.
     *
     * <p>The future fails with {@link DatabaseException} if the work throws {@link SQLException},
     * and with {@link IllegalStateException} if the database is not open, closed or FAILED, or if
     * the work tried something the guard refuses.
     *
     * <p>After the work, the connection is checked for a transaction left open. If one is found
     * it is rolled back and the future fails, even if the work itself returned normally. If the
     * connection cannot be confirmed clean, the manager becomes FAILED.
     *
     * <p>Callbacks attached with non-async methods such as {@code thenAccept} may run on the
     * database thread. Use the {@code ...Async} variants, or the server scheduler, to continue
     * elsewhere.
     *
     * @throws IllegalStateException if called from the database thread. Waiting there for the
     *     new work would deadlock, because the thread would be waiting for itself.
     */
    public <T> CompletableFuture<T> submit(SqlWork<T> work) {
        Objects.requireNonNull(work, "work");
        return submitInternal(connection -> runGuarded(connection, work));
    }

    /**
     * Runs work with the real connection, for code in this package that controls transactions
     * itself, such as {@link MigrationRunner}. The same after-work check as {@link #submit}
     * applies. Anything that runs code from outside this package must hand it a guarded
     * connection through {@link #runGuarded}.
     */
    <T> CompletableFuture<T> submitInternal(SqlWork<T> work) {
        Objects.requireNonNull(work, "work");
        return enqueue(() -> {
            Connection current = connection;
            if (current == null) {
                throw new IllegalStateException("Database is not open");
            }
            try {
                return runAndCheckState(current, work);
            } catch (SQLException e) {
                throw new DatabaseException("Database operation failed", e);
            }
        });
    }

    /** Runs work with a guarded view of {@code connection} that stops working once the work returns. */
    static <T> T runGuarded(Connection connection, SqlWork<T> work) throws SQLException {
        try (ConnectionGuard guard = new ConnectionGuard(connection)) {
            return work.run(guard.connection());
        }
    }

    private <T> T runAndCheckState(Connection current, SqlWork<T> work) throws SQLException {
        T result;
        try {
            result = work.run(current);
        } catch (SQLException | RuntimeException failure) {
            checkStateAfterWork(current, failure);
            throw failure;
        }
        checkStateAfterWork(current, null);
        return result;
    }

    /**
     * Makes sure the work left no transaction open. A leftover transaction is rolled back and
     * reported: as the failure of successful work, or as a suppressed exception on the work's
     * own failure. If the connection cannot be confirmed clean, the manager fails closed.
     */
    private void checkStateAfterWork(Connection current, Throwable failure) {
        if (fatalError.get() != null || (failure != null && findError(failure) != null)) {
            return; // the fatal-error path already handles this connection
        }
        if (failure instanceof CommitOutcomeUnknownException) {
            // The connection may look clean, but what the database now holds is not known.
            if (!closed.get()) {
                failClosed(failure);
            }
            return;
        }
        String leftover;
        try {
            leftover = describeOpenTransaction(current);
            if (leftover == null) {
                return;
            }
            rollBackLeftover(current);
            String stillOpen = describeOpenTransaction(current);
            if (stillOpen != null) {
                throw new SQLException("still " + stillOpen + " after rolling back");
            }
        } catch (SQLException | RuntimeException e) {
            DatabaseException uncertain = new DatabaseException(
                    "Could not confirm the database connection is back in a clean state after database work", e);
            if (!closed.get()) {
                failClosed(uncertain);
            }
            if (failure != null) {
                failure.addSuppressed(uncertain);
                return;
            }
            throw uncertain;
        }
        IllegalStateException leak = new IllegalStateException("Database work left " + leftover
                + "; it was rolled back. Do not control transactions inside database work.");
        logger.warning(leak.getMessage());
        if (failure != null) {
            failure.addSuppressed(leak);
            return;
        }
        throw leak;
    }

    // Null if the connection is in auto-commit mode with no transaction open, otherwise what is open.
    private static String describeOpenTransaction(Connection connection) throws SQLException {
        if (!connection.getAutoCommit()) {
            return "auto-commit turned off, with a transaction open";
        }
        if (transactionOpen(connection)) {
            return "a transaction open that was started with SQL";
        }
        return null;
    }

    // Asks SQLite itself, not the driver's auto-commit flag: a plain BEGIN fails inside a transaction.
    // If it succeeds, the empty transaction it started (which takes no lock) is ended again.
    private static boolean transactionOpen(Connection connection) throws SQLException {
        try {
            execute(connection, "BEGIN");
        } catch (SQLException e) {
            if (String.valueOf(e.getMessage()).contains("within a transaction")) {
                return true;
            }
            throw e;
        }
        execute(connection, "ROLLBACK");
        return false;
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    // Only reached if something turned the driver's auto-commit flag off, which this class never
    // does and the guard refuses to work. Kept as a last line of defence.
    private static void rollBackLeftover(Connection connection) throws SQLException {
        if (!connection.getAutoCommit()) {
            connection.rollback();
            // Only now: with the work rolled back, turning auto-commit on commits nothing.
            connection.setAutoCommit(true);
        } else {
            execute(connection, "ROLLBACK");
        }
    }

    /**
     * Queues work to run on the database thread inside one transaction.
     *
     * <p>The transaction is controlled with SQL on the real connection: {@code BEGIN IMMEDIATE}
     * before the work, {@code COMMIT} after it. The driver's auto-commit flag stays on throughout:
     * its own transaction methods start the next transaction straight after every commit or
     * rollback, which could fail after the commit had already happened.
     *
     * <ul>
     *   <li>BEGIN fails (for example SQLITE_BUSY while another process holds the write lock): the
     *       work does not run and the future fails. The manager stays usable once SQLite confirms
     *       no transaction is open.</li>
     *   <li>The work throws anything, including an {@link Error}: the transaction is rolled back
     *       and the original exception is reported.</li>
     *   <li>COMMIT succeeds: the work is committed.</li>
     *   <li>COMMIT fails and SQLite still holds the transaction: nothing was committed; it is
     *       rolled back and the COMMIT failure is reported.</li>
     *   <li>COMMIT fails and no transaction is left: SQLite ended it on its own, and whether the
     *       work was committed cannot be proven. The future fails with a
     *       {@link CommitOutcomeUnknownException} and the manager becomes FAILED.</li>
     *   <li>ROLLBACK fails and the transaction may still be open: the connection is closed (SQLite
     *       rolls back an open transaction when its connection closes) and the manager becomes
     *       FAILED. An Error anywhere also makes it FAILED.</li>
     * </ul>
     * Problems met while recovering are kept as suppressed exceptions on the reported one.
     *
     * <p>Use this for every piece of work that writes more than one statement, so a failure
     * never leaves half of the changes behind.
     *
     * @throws IllegalStateException if called from the database thread. Transactions cannot be
     *     nested; do all the work of one transaction inside a single {@code SqlWork}.
     */
    public <T> CompletableFuture<T> inTransaction(SqlWork<T> work) {
        Objects.requireNonNull(work, "work");
        // The transaction is controlled on the real connection; the work only sees the guarded one.
        return submitInternal(connection -> runInTransaction(connection, real -> runGuarded(real, work)));
    }

    // Package-private so tests can drive it with a connection whose SQL fails.
    static <T> T runInTransaction(Connection connection, SqlWork<T> work) throws SQLException {
        if (!connection.getAutoCommit()) {
            throw new IllegalStateException(
                    "A transaction is already active on this connection. Nested transactions are not supported.");
        }
        try {
            execute(connection, "BEGIN IMMEDIATE");
        } catch (SQLException beginFailed) {
            if (String.valueOf(beginFailed.getMessage()).contains("within a transaction")) {
                throw new IllegalStateException(
                        "A transaction is already active on this connection. Nested transactions are not supported.",
                        beginFailed);
            }
            // For example SQLITE_BUSY: another process held the write lock past the busy timeout.
            // BEGIN should leave nothing open, but SQLite is asked rather than trusted.
            rollBackIfOpen(connection, beginFailed);
            throw beginFailed;
        }
        T result;
        try {
            result = work.run(connection);
        } catch (Throwable failure) {
            // Errors are rolled back too, then rethrown unchanged: they are not treated as handled.
            rollBackAfterFailure(connection, failure);
            throw failure;
        }
        try {
            execute(connection, "COMMIT");
        } catch (SQLException commitFailed) {
            throw afterFailedCommit(connection, commitFailed);
        }
        return result;
    }

    // Decides what a failed COMMIT means, by asking SQLite whether the transaction is still open.
    private static SQLException afterFailedCommit(Connection connection, SQLException commitFailed) {
        boolean stillOpen;
        try {
            stillOpen = transactionOpen(connection);
        } catch (Throwable e) {
            commitFailed.addSuppressed(e);
            return new CommitOutcomeUnknownException("COMMIT failed and the transaction state could not be"
                    + " checked, so whether the work was committed is unknown", commitFailed);
        }
        if (stillOpen) {
            // SQLite still holds the transaction, so nothing was committed. Roll it back.
            rollBackAfterFailure(connection, commitFailed);
            return commitFailed;
        }
        return new CommitOutcomeUnknownException("COMMIT failed and SQLite has already ended the transaction,"
                + " so whether the work was committed cannot be proven", commitFailed);
    }

    // Each step below catches Throwable, Errors included, and keeps it as suppressed on the
    // original failure, so neither the original nor the follow-up problem is lost.

    // Rolls the transaction back. If ROLLBACK fails and the transaction may still be open, the
    // connection is closed instead: SQLite rolls back an open transaction when its connection
    // closes, and the check after the work then fails the manager closed. No transaction left
    // means SQLite already rolled it back: it was never committed, so that is safe.
    private static void rollBackAfterFailure(Connection connection, Throwable failure) {
        try {
            execute(connection, "ROLLBACK");
            return;
        } catch (Throwable e) {
            failure.addSuppressed(e);
        }
        try {
            if (!transactionOpen(connection)) {
                return;
            }
        } catch (Throwable e) {
            failure.addSuppressed(e);
        }
        closeAfterFailedRollback(connection, failure);
    }

    private static void rollBackIfOpen(Connection connection, Throwable failure) {
        try {
            if (!transactionOpen(connection)) {
                return;
            }
        } catch (Throwable e) {
            failure.addSuppressed(e);
            return; // the check after the work asks again and fails closed if it still cannot tell
        }
        rollBackAfterFailure(connection, failure);
    }

    private static void closeAfterFailedRollback(Connection connection, Throwable failure) {
        try {
            connection.close();
        } catch (Throwable e) {
            failure.addSuppressed(e);
        }
    }

    /** Returns true if the current thread is the database thread. */
    /** The database file. */
    public Path file() {
        return file;
    }

    public boolean isDatabaseThread() {
        return Thread.currentThread() == databaseThread;
    }

    /** Returns true once a fatal {@link Error} has made this manager refuse all work. */
    public boolean isFailed() {
        return fatalError.get() != null;
    }

    /** Closes the database, waiting up to 10 seconds for queued work. See {@link #close(Duration)}. */
    @Override
    public void close() {
        close(DEFAULT_CLOSE_TIMEOUT);
    }

    /**
     * Stops accepting new work, lets queued work finish in order, then closes the connection
     * on the database thread.
     *
     * <p>If that does not finish within {@code timeout}:
     * <ul>
     *   <li>work that never started fails with {@link IllegalStateException};</li>
     *   <li>the database thread is interrupted, which stops Java code that checks for it but
     *       <b>not a JDBC call already inside SQLite</b>. That call may keep running, and may
     *       still commit, after this method returns;</li>
     *   <li>one forced close is started on a separate daemon thread, and this method waits at
     *       most {@value #FORCE_CLOSE_WAIT_MILLIS} ms more for it. The calling thread never runs
     *       {@code Connection.close()} itself, because that call blocks until the running SQLite
     *       call ends.</li>
     * </ul>
     *
     * <p>New work is rejected from the moment this is first called. The database file and its
     * {@code -wal} and {@code -shm} files are left in place: SQLite needs them to recover.
     *
     * <p>Calling this again, or from several threads, never starts a second forced close; it
     * only waits up to {@code timeout} for the close already under way. It is also safe after
     * the manager has FAILED.
     *
     * @return true only if the connection is confirmed closed (or was never opened); false if
     *     it may still be open when this returns
     * @throws IllegalStateException if called from the database thread
     */
    public boolean close(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (isDatabaseThread()) {
            throw new IllegalStateException("close() cannot be called from the database thread");
        }
        if (closed.compareAndSet(false, true)) {
            try {
                // Runs after everything already queued, because the executor is first-in, first-out.
                executor.execute(this::closeConnection);
            } catch (RejectedExecutionException alreadyFailed) {
                // A fatal error already stopped the executor and is closing the connection itself.
            }
            executor.shutdown();
        }

        if (awaitConnectionClosed(timeout)) {
            return true;
        }
        startForcedClose(timeout);
        if (awaitConnectionClosed(Duration.ofMillis(FORCE_CLOSE_WAIT_MILLIS))) {
            return true;
        }
        logger.severe("SQLite database " + file + " is still open: a JDBC call is still running inside SQLite."
                + " It will be closed when that call ends. Any transaction it leaves unfinished is rolled back"
                + " the next time the database is opened.");
        return false;
    }

    // Returns true if the connection was closed within the wait.
    private boolean awaitConnectionClosed(Duration wait) {
        try {
            connectionClosed.get(wait.toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (TimeoutException e) {
            return false;
        } catch (ExecutionException e) {
            // closeConnection() already logged why; the connection may still be open.
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void startForcedClose(Duration timeout) {
        if (!forcedCloseStarted.compareAndSet(false, true)) {
            return;
        }
        logger.warning("Database work did not finish within " + timeout + ". Rejecting queued work, interrupting"
                + " the database thread and force-closing the connection. A JDBC call already running inside"
                + " SQLite cannot be interrupted and may still finish, or commit, after this.");
        failPending(executor.shutdownNow(), "Database closed before this work could run", null);
        Thread closer = new Thread(this::closeConnection, FORCE_CLOSE_THREAD_NAME);
        closer.setDaemon(true);
        closer.start();
    }

    // Runs on the database thread, after work there threw an Error or left the connection in a
    // state that could not be confirmed clean. Either way the connection is not trusted again.
    private void failClosed(Throwable fatal) {
        if (!fatalError.compareAndSet(null, fatal)) {
            return;
        }
        logger.log(Level.SEVERE, "GameCore database is now FAILED: a fatal error on the database thread, or a"
                + " connection whose state could not be confirmed. Queued and new database work is refused and the"
                + " connection is being closed; SQLite rolls back any unfinished transaction. Restart the server"
                + " to recover.", fatal);
        failPending(executor.shutdownNow(), "Database FAILED before this work could run", fatal);
        // shutdownNow() interrupted this thread too; clear that before closing the connection.
        Thread.interrupted();
        try {
            closeConnection();
        } catch (Throwable closeFailure) {
            fatal.addSuppressed(closeFailure);
        }
    }

    private <T> CompletableFuture<T> enqueue(Supplier<T> task) {
        if (isDatabaseThread()) {
            throw new IllegalStateException(
                    "Already on the database thread. Run the work directly instead of submitting it again.");
        }
        IllegalStateException refused = refusal();
        if (refused != null) {
            return CompletableFuture.failedFuture(refused);
        }
        DatabaseTask<T> databaseTask = new DatabaseTask<>(task);
        try {
            executor.execute(databaseTask);
        } catch (RejectedExecutionException e) {
            IllegalStateException rejected = Objects.requireNonNullElseGet(refusal(),
                    () -> new IllegalStateException("Database is closed"));
            rejected.addSuppressed(e);
            databaseTask.future.completeExceptionally(rejected);
        }
        return databaseTask.future;
    }

    // Why new work is refused right now, or null if it is accepted.
    private IllegalStateException refusal() {
        Throwable fatal = fatalError.get();
        if (fatal != null) {
            return new IllegalStateException("Database FAILED after a fatal error; restart the server", fatal);
        }
        if (closed.get()) {
            return new IllegalStateException("Database is closed");
        }
        return null;
    }

    private void createParentDirectory() {
        Path parent = file.getParent();
        if (parent == null) {
            return;
        }
        try {
            Files.createDirectories(parent);
        } catch (IOException e) {
            throw new DatabaseException("Could not create database folder " + parent, e);
        }
    }

    // These pragmas only take effect outside a transaction, so they run right after connecting.
    private static void configure(Connection connection) throws SQLException {
        // WAL lets readers and the writer work without blocking each other, and survives crashes well.
        try (PreparedStatement statement = connection.prepareStatement("PRAGMA journal_mode = WAL");
             ResultSet result = statement.executeQuery()) {
            String mode = result.next() ? result.getString(1) : null;
            if (!"wal".equalsIgnoreCase(mode)) {
                throw new SQLException("Could not enable WAL journal mode, SQLite reported: " + mode);
            }
        }
        // SQLite ignores foreign keys unless each connection turns them on.
        try (PreparedStatement statement = connection.prepareStatement("PRAGMA foreign_keys = ON")) {
            statement.execute();
        }
        // Wait instead of failing at once if another process, such as a backup tool, holds a lock.
        try (PreparedStatement statement = connection.prepareStatement("PRAGMA busy_timeout = 5000")) {
            statement.execute();
        }
    }

    // Runs on the database thread normally, or on the forced-close thread after a timeout.
    // Synchronized so the two can never close the connection at the same time.
    private synchronized void closeConnection() {
        if (connectionClosed.isDone()) {
            return;
        }
        Connection current = connection;
        if (current == null) {
            connectionClosed.complete(null); // never opened, or opening failed
            return;
        }
        try {
            // Blocks while another thread is inside a SQLite call on this connection.
            current.close();
            connection = null;
            // Log before completing, so this line comes before anything the waiting caller logs next.
            logger.info("Closed SQLite database " + file);
            connectionClosed.complete(null);
        } catch (SQLException | RuntimeException e) {
            connectionClosed.completeExceptionally(e);
            logger.log(Level.SEVERE, "Could not close SQLite database " + file + "; it may still be open", e);
        } catch (Error e) {
            connectionClosed.completeExceptionally(e);
            logger.log(Level.SEVERE, "Fatal error while closing SQLite database " + file, e);
            throw e;
        }
    }

    private void closeQuietly(Connection opened) {
        try {
            opened.close();
        } catch (SQLException e) {
            logger.log(Level.FINE, "Ignoring error while closing a half-opened connection", e);
        }
    }

    private static void failPending(List<Runnable> neverStarted, String message, Throwable cause) {
        for (Runnable runnable : neverStarted) {
            if (runnable instanceof DatabaseTask<?> task) {
                task.future.completeExceptionally(new IllegalStateException(message, cause));
            }
        }
    }

    // Finds an Error in a failure, its causes or its suppressed exceptions, such as an Error
    // thrown by a rollback and attached to the original SQLException.
    static Error findError(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Throwable> pending = new ArrayDeque<>();
        pending.push(failure);
        while (!pending.isEmpty()) {
            Throwable current = pending.pop();
            if (!seen.add(current)) {
                continue;
            }
            if (current instanceof Error error) {
                return error;
            }
            if (current.getCause() != null) {
                pending.push(current.getCause());
            }
            for (Throwable suppressed : current.getSuppressed()) {
                pending.push(suppressed);
            }
        }
        return null;
    }

    /** Wraps queued work so its future can be failed if the work never gets to run. */
    private final class DatabaseTask<T> implements Runnable {

        private final Supplier<T> task;
        private final CompletableFuture<T> future = new CompletableFuture<>();

        private DatabaseTask(Supplier<T> task) {
            this.task = task;
        }

        @Override
        public void run() {
            T result;
            try {
                result = task.get();
            } catch (Error error) {
                // Not swallowed: the manager fails closed, the caller is told, and the Error is
                // rethrown so it also ends this thread. The stopped executor starts no new one.
                failClosed(error);
                future.completeExceptionally(error);
                throw error;
            } catch (Throwable failure) {
                Error hidden = findError(failure);
                if (hidden != null) {
                    // For example an Error from a rollback, kept as suppressed on the original failure.
                    failClosed(hidden);
                }
                future.completeExceptionally(failure);
                return;
            }
            future.complete(result);
        }
    }
}
