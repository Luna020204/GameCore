package com.ourserver.gamecore.database;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MigrationRunnerTest {

    private static final Logger LOGGER = Logger.getLogger(MigrationRunnerTest.class.getName());
    private static final long WAIT_SECONDS = 10;
    private static final Instant NOW = Instant.parse("2026-10-21T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static final Migration V1 = Migration.ofStatements(1, "Create alpha table",
            "CREATE TABLE alpha (id INTEGER PRIMARY KEY)");
    private static final Migration V2 = Migration.ofStatements(2, "Create beta table",
            "CREATE TABLE beta (id INTEGER PRIMARY KEY)");
    private static final Migration V3 = Migration.ofStatements(3, "Create gamma table",
            "CREATE TABLE gamma (id INTEGER PRIMARY KEY)");

    @TempDir
    Path tempDir;

    private Path file;
    private DatabaseManager database;

    @BeforeEach
    void openDatabase() throws Exception {
        file = tempDir.resolve("gamecore.db");
        database = new DatabaseManager(file, LOGGER);
        await(database.open());
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    // --- first run, re-run, new versions ---

    @Test
    void firstRunCreatesTheVersionTableAndAppliesEveryMigration() throws Exception {
        MigrationResult result = migrate(V1, V2);

        assertEquals(new MigrationResult(0, 2, List.of(1, 2)), result);
        assertEquals(List.of("alpha", "beta", "schema_version"), userTables());
        assertEquals(List.of("1|Create alpha table|" + NOW.toEpochMilli(), "2|Create beta table|" + NOW.toEpochMilli()),
                versionRows());
    }

    @Test
    void emptyMigrationListOnANewDatabaseIsVersionZero() throws Exception {
        MigrationResult result = migrate();

        assertEquals(new MigrationResult(0, 0, List.of()), result);
        assertEquals(List.of("schema_version"), userTables());
    }

    @Test
    void productionMigrationListStartsWithThePlayersTableAsV1() {
        List<Migration> production = Migrations.all();

        assertEquals(1, production.get(0).version());
        assertEquals("Create players table", production.get(0).description());
        for (int i = 0; i < production.size(); i++) {
            assertEquals(i + 1, production.get(i).version());
        }
    }

    @Test
    void reRunAppliesNothing() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        Migration counted = new Migration(1, "Counted", connection -> {
            runs.incrementAndGet();
            return null;
        });

        migrate(counted);
        MigrationResult second = migrate(counted);

        assertEquals(1, runs.get());
        assertEquals(new MigrationResult(1, 1, List.of()), second);
    }

    @Test
    void addingANewVersionAppliesOnlyThatVersion() throws Exception {
        migrate(V1, V2);

        MigrationResult result = migrate(V1, V2, V3);

        assertEquals(new MigrationResult(2, 3, List.of(3)), result);
        assertTrue(userTables().contains("gamma"));
    }

    // --- failure, rollback, retry ---

    @Test
    void failingMigrationIsRolledBackWithItsVersionRowAndEarlierOnesStay() throws Exception {
        Migration brokenV2 = Migration.ofStatements(2, "Create beta table",
                "CREATE TABLE beta (id INTEGER PRIMARY KEY)",
                "INSERT INTO missing_table VALUES (1)");

        Throwable failure = failureOf(new MigrationRunner(List.of(V1, brokenV2), CLOCK, LOGGER).migrate(database));

        assertInstanceOf(MigrationException.class, failure);
        assertTrue(failure.getMessage().contains("V2"));
        assertFalse(userTables().contains("beta"), "the half-applied V2 table was rolled back");
        assertTrue(userTables().contains("alpha"), "V1 committed before V2 failed");
        assertEquals(1, versionRows().size());
    }

    @Test
    void retryAfterAFixContinuesFromTheFailedVersion() throws Exception {
        Migration brokenV2 = Migration.ofStatements(2, "Create beta table", "NOT VALID SQL");
        failureOf(new MigrationRunner(List.of(V1, brokenV2), CLOCK, LOGGER).migrate(database));

        MigrationResult retry = migrate(V1, V2);

        assertEquals(new MigrationResult(1, 2, List.of(2)), retry);
        assertTrue(userTables().contains("beta"));
    }

    @Test
    void runtimeExceptionInAMigrationFailsTheFutureAndRollsBack() throws Exception {
        Migration throwing = new Migration(1, "Throws", connection -> {
            try (PreparedStatement statement = connection.prepareStatement("CREATE TABLE alpha (id INTEGER)")) {
                statement.execute();
            }
            throw new IllegalStateException("boom");
        });

        Throwable failure = failureOf(new MigrationRunner(List.of(throwing), CLOCK, LOGGER).migrate(database));

        assertInstanceOf(MigrationException.class, failure);
        assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertEquals(List.of("schema_version"), userTables());
        assertTrue(versionRows().isEmpty());
    }

    // --- review finding M4c: a migration cannot split the runner's transaction ---

    @Test
    void commitStatementInOfStatementsIsRefusedWhenTheMigrationIsCreated() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Migration.ofStatements(1,
                "Commits early then fails",
                "CREATE TABLE early (id INTEGER)", "COMMIT", "CREATE TABLE late (id INTEGER)", "NOT VALID SQL"));

        assertTrue(e.getMessage().contains("statement 2"), e.getMessage());
    }

    @Test
    void commitStatementRunByAMigrationBodyIsRefusedAndNothingIsLeftBehind() throws Exception {
        Migration commitsEarly = new Migration(1, "Commits early then fails", connection -> {
            for (String sql : List.of("CREATE TABLE early (id INTEGER)", "COMMIT", "CREATE TABLE late (id INTEGER)")) {
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    statement.execute();
                }
            }
            return null;
        });

        Throwable failure = failureOf(new MigrationRunner(List.of(commitsEarly), CLOCK, LOGGER).migrate(database));

        assertInstanceOf(MigrationException.class, failure);
        assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertEquals(List.of("schema_version"), userTables(), "the rollback really removed everything");
        assertTrue(versionRows().isEmpty());
    }

    @Test
    void migrationBodyCannotCommitThroughTheConnection() throws Exception {
        Migration commits = new Migration(1, "Commits through JDBC", connection -> {
            try (PreparedStatement statement = connection.prepareStatement("CREATE TABLE early (id INTEGER)")) {
                statement.execute();
            }
            connection.commit();
            return null;
        });

        Throwable failure = failureOf(new MigrationRunner(List.of(commits), CLOCK, LOGGER).migrate(database));

        assertInstanceOf(MigrationException.class, failure);
        assertEquals(List.of("schema_version"), userTables());
        assertTrue(versionRows().isEmpty());
        // The next start applies a corrected V1 normally.
        assertEquals(new MigrationResult(0, 1, List.of(1)), migrate(V1));
    }

    // --- review finding M3: one statement per string ---

    @Test
    void m3TwoStatementsInOneStringAreRefusedWhenTheMigrationIsCreated() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Migration.ofStatements(1,
                "Two tables in one string", "CREATE TABLE a (id INTEGER); CREATE TABLE b (id INTEGER)"));

        assertTrue(e.getMessage().contains("statement 1"), e.getMessage());
    }

    @Test
    void ofStatementsRefusesStateChangingPragmasAndAttach() {
        assertThrows(IllegalArgumentException.class,
                () -> Migration.ofStatements(1, "Pragma", "PRAGMA foreign_keys = OFF"));
        assertThrows(IllegalArgumentException.class,
                () -> Migration.ofStatements(1, "Pragma", "PRAGMA journal_mode(DELETE)"));
        assertThrows(IllegalArgumentException.class,
                () -> Migration.ofStatements(1, "Attach", "ATTACH DATABASE 'other.db' AS other"));
    }

    @Test
    void m3TwoStatementsPreparedByAMigrationBodyLeaveNoTableAndNoVersion() throws Exception {
        Migration twoAtOnce = new Migration(1, "Two tables in one prepare", connection -> {
            try (PreparedStatement statement = connection.prepareStatement("CREATE TABLE early (id INTEGER)")) {
                statement.execute();
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "CREATE TABLE a (id INTEGER); CREATE TABLE b (id INTEGER)")) {
                statement.execute();
            }
            return null;
        });

        Throwable failure = failureOf(new MigrationRunner(List.of(twoAtOnce), CLOCK, LOGGER).migrate(database));

        assertInstanceOf(MigrationException.class, failure);
        assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertEquals(List.of("schema_version"), userTables(), "the table created first was rolled back too");
        assertTrue(versionRows().isEmpty());
    }

    @Test
    void triggerMigrationIsAppliedAsOneStatement() throws Exception {
        Migration withTrigger = Migration.ofStatements(1, "Audit trigger",
                "CREATE TABLE items (id INTEGER PRIMARY KEY)",
                "CREATE TABLE item_audit (item_id INTEGER, note TEXT)",
                """
                CREATE TRIGGER items_audit AFTER INSERT ON items
                BEGIN
                    INSERT INTO item_audit (item_id, note) VALUES (NEW.id, 'added; first');
                    INSERT INTO item_audit (item_id, note) VALUES (NEW.id, CASE WHEN NEW.id > 0 THEN 'positive' END);
                END;""");

        migrate(withTrigger);
        runSql("INSERT INTO items (id) VALUES (7)");

        List<String> audit = await(database.submit(connection -> queryStrings(connection,
                "SELECT item_id || ':' || note FROM item_audit ORDER BY rowid")));
        assertEquals(List.of("7:added; first", "7:positive"), audit);
    }

    // --- invalid migration lists (rejected before touching the database) ---

    @Test
    void duplicateVersionsAreRejected() throws Exception {
        Migration otherV1 = Migration.ofStatements(1, "Another V1", "CREATE TABLE other (id INTEGER)");

        assertMigrationRefused(failureOf(new MigrationRunner(List.of(V1, otherV1), CLOCK, LOGGER).migrate(database)));
        assertTrue(userTables().isEmpty(), "nothing was created");
    }

    @Test
    void gapsInVersionsAreRejected() throws Exception {
        assertMigrationRefused(failureOf(new MigrationRunner(List.of(V1, V3), CLOCK, LOGGER).migrate(database)));
        assertTrue(userTables().isEmpty());
    }

    @Test
    void listNotStartingAtOneIsRejected() throws Exception {
        assertMigrationRefused(failureOf(new MigrationRunner(List.of(V2), CLOCK, LOGGER).migrate(database)));
    }

    @Test
    void versionZeroAndBlankDescriptionsCannotBeCreated() {
        assertThrows(IllegalArgumentException.class, () -> Migration.ofStatements(0, "Zero", "SELECT 1"));
        assertThrows(IllegalArgumentException.class, () -> Migration.ofStatements(1, " ", "SELECT 1"));
        assertThrows(IllegalArgumentException.class, () -> Migration.ofStatements(1, "No statements"));
    }

    // --- recorded state that does not match the code ---

    @Test
    void downgradeIsRejected() throws Exception {
        migrate(V1, V2);

        Throwable failure = failureOf(new MigrationRunner(List.of(V1), CLOCK, LOGGER).migrate(database));

        assertMigrationRefused(failure);
        assertTrue(failure.getMessage().contains("downgrade"));
        assertEquals(2, versionRows().size());
    }

    @Test
    void changedDescriptionIsRejected() throws Exception {
        migrate(V1);
        Migration renamedV1 = Migration.ofStatements(1, "Create alpha table, edited", "SELECT 1");

        Throwable failure = failureOf(new MigrationRunner(List.of(renamedV1, V2), CLOCK, LOGGER).migrate(database));

        assertMigrationRefused(failure);
        assertFalse(userTables().contains("beta"), "V2 was not applied after the mismatch");
    }

    @Test
    void gapInRecordedVersionsIsRejected() throws Exception {
        migrate();
        runSql("INSERT INTO schema_version (version, description, applied_at) VALUES (1, 'Create alpha table', 0)");
        runSql("INSERT INTO schema_version (version, description, applied_at) VALUES (3, 'Create gamma table', 0)");

        assertMigrationRefused(failureOf(new MigrationRunner(List.of(V1, V2, V3), CLOCK, LOGGER).migrate(database)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // missing column
            "CREATE TABLE schema_version (version INTEGER NOT NULL PRIMARY KEY, description TEXT NOT NULL)",
            // description may be NULL
            "CREATE TABLE schema_version (version INTEGER NOT NULL PRIMARY KEY, description TEXT,"
                    + " applied_at INTEGER NOT NULL)",
            // version is not the primary key
            "CREATE TABLE schema_version (version INTEGER NOT NULL, description TEXT NOT NULL,"
                    + " applied_at INTEGER NOT NULL)",
            // wrong type
            "CREATE TABLE schema_version (version TEXT NOT NULL PRIMARY KEY, description TEXT NOT NULL,"
                    + " applied_at INTEGER NOT NULL)",
            // extra column
            "CREATE TABLE schema_version (version INTEGER NOT NULL PRIMARY KEY, description TEXT NOT NULL,"
                    + " applied_at INTEGER NOT NULL, note TEXT)"
    })
    void wrongVersionTableStructureIsRejected(String createTable) throws Exception {
        runSql(createTable);

        assertMigrationRefused(failureOf(new MigrationRunner(List.of(V1), CLOCK, LOGGER).migrate(database)));
        assertFalse(userTables().contains("alpha"));
    }

    // --- databases whose version is unknown ---

    @Test
    void tablesWithoutAVersionTableAreRejected() throws Exception {
        runSql("CREATE TABLE legacy (id INTEGER PRIMARY KEY)");

        Throwable failure = failureOf(new MigrationRunner(List.of(V1), CLOCK, LOGGER).migrate(database));

        assertMigrationRefused(failure);
        assertTrue(failure.getMessage().contains("legacy"));
        assertEquals(List.of("legacy"), userTables(), "no version table was created");
    }

    @Test
    void emptyVersionTableAlongsideOtherTablesIsRejected() throws Exception {
        migrate(); // creates an empty schema_version
        runSql("CREATE TABLE legacy (id INTEGER PRIMARY KEY)");

        assertMigrationRefused(failureOf(new MigrationRunner(List.of(V1), CLOCK, LOGGER).migrate(database)));
        assertFalse(userTables().contains("alpha"));
    }

    // --- restart, threading, isolation ---

    @Test
    void versionSurvivesClosingAndReopening() throws Exception {
        migrate(V1, V2);
        assertTrue(database.close(java.time.Duration.ofSeconds(WAIT_SECONDS)));

        database = new DatabaseManager(file, LOGGER);
        await(database.open());
        MigrationResult afterRestart = migrate(V1, V2);

        assertEquals(new MigrationResult(2, 2, List.of()), afterRestart);
    }

    @Test
    void migrationsRunOnTheDatabaseThread() throws Exception {
        AtomicReference<String> threadName = new AtomicReference<>();
        Migration recording = new Migration(1, "Records thread", connection -> {
            threadName.set(Thread.currentThread().getName());
            return null;
        });

        migrate(recording);

        assertEquals(DatabaseManager.THREAD_NAME, threadName.get());
    }

    @Test
    void otherDatabaseWorkCannotRunInTheMiddleOfAMigrationRun() throws Exception {
        CountDownLatch insideV1 = new CountDownLatch(1);
        CountDownLatch releaseV1 = new CountDownLatch(1);
        Migration slowV1 = new Migration(1, "Slow", connection -> {
            insideV1.countDown();
            awaitLatch(releaseV1);
            return null;
        });

        CompletableFuture<MigrationResult> running =
                new MigrationRunner(List.of(slowV1, V2), CLOCK, LOGGER).migrate(database);
        assertTrue(insideV1.await(WAIT_SECONDS, TimeUnit.SECONDS));
        CompletableFuture<Integer> versionSeenByOtherWork = database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("SELECT MAX(version) FROM schema_version");
                 ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        });
        releaseV1.countDown();

        await(running);
        assertEquals(2, await(versionSeenByOtherWork), "the other work ran only after the whole run finished");
    }

    // --- helpers ---

    private MigrationResult migrate(Migration... migrations) throws Exception {
        return await(new MigrationRunner(List.of(migrations), CLOCK, LOGGER).migrate(database));
    }

    private static void assertMigrationRefused(Throwable failure) {
        assertInstanceOf(MigrationException.class, failure);
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static Throwable failureOf(CompletableFuture<?> future) {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> future.get(WAIT_SECONDS, TimeUnit.SECONDS));
        return e.getCause();
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertTrue(latch.await(WAIT_SECONDS, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private void runSql(String sql) throws Exception {
        await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.execute();
            }
            return null;
        }));
    }

    private List<String> userTables() throws Exception {
        return await(database.submit(connection -> queryStrings(connection,
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite\\_%' ESCAPE '\\'"
                        + " ORDER BY name")));
    }

    private List<String> versionRows() throws Exception {
        return await(database.submit(connection -> queryStrings(connection,
                "SELECT version || '|' || description || '|' || applied_at FROM schema_version ORDER BY version")));
    }

    private static List<String> queryStrings(Connection connection, String sql) throws SQLException {
        List<String> values = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                values.add(result.getString(1));
            }
        }
        return values;
    }
}
