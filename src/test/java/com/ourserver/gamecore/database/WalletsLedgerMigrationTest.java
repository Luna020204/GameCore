package com.ourserver.gamecore.database;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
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
 * The production migration V2 (wallets, ledger, ledger entry types) against a real SQLite file,
 * through the real runner and manager. Carries over the isolated checks made while designing GC-201.
 */
class WalletsLedgerMigrationTest {

    private static final Logger LOGGER = Logger.getLogger(WalletsLedgerMigrationTest.class.getName());
    private static final long WAIT_SECONDS = 10;
    private static final Instant NOW = Instant.parse("2026-10-27T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String A = "11111111-1111-4111-8111-111111111111";
    private static final String B = "22222222-2222-4222-8222-222222222222";
    private static final String GHOST = "33333333-3333-4333-8333-333333333333";
    private static final long MAX = 1_000_000_000_000_000L;
    // This test covers V2, so it runs the production list up to V2. Later versions have their own tests.
    private static final List<Migration> UP_TO_V2 = List.of(Migrations.V1_PLAYERS, Migrations.V2_WALLETS_AND_LEDGER);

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

    // --- applying V2 ---

    @Test
    void productionListAddsV2RightAfterV1() {
        List<Migration> production = Migrations.all();

        assertEquals(UP_TO_V2, production.subList(0, 2));
        assertEquals(2, production.get(1).version());
        assertEquals("Create wallets and ledger", production.get(1).description());
    }

    @Test
    void newDatabaseAppliesV1AndV2() throws Exception {
        assertEquals(new MigrationResult(0, 2, List.of(1, 2)), migrate());

        assertEquals(List.of("1|Create players table|" + NOW.toEpochMilli(),
                "2|Create wallets and ledger|" + NOW.toEpochMilli()), versionRows());
        assertEquals(List.of(
                "index|ledger_entries_from", "index|ledger_entries_to",
                "table|ledger_entries", "table|ledger_entry_types", "table|players", "table|schema_version",
                "table|wallets",
                "trigger|ledger_entries_no_delete", "trigger|ledger_entries_no_update", "trigger|ledger_entries_shape",
                "trigger|ledger_entry_types_no_delete", "trigger|ledger_entry_types_no_update"), schemaObjects());
        assertEquals(List.of("MINT|0|1", "SINK|1|0", "TRANSFER|1|1"),
                queryStrings("SELECT type || '|' || has_from || '|' || has_to FROM ledger_entry_types ORDER BY type"));
    }

    @Test
    void restartDoesNotRunV2Again() throws Exception {
        migrate();
        seedTwoWallets();
        restart();

        assertEquals(new MigrationResult(2, 2, List.of()), migrate());
        assertEquals(List.of("2"), queryStrings("SELECT count(*) FROM schema_version"));
        assertEquals(List.of("2"), queryStrings("SELECT count(*) FROM wallets"));
    }

    @Test
    void v1DatabaseIsUpgradedToV2AndKeepsItsPlayers() throws Exception {
        await(new MigrationRunner(List.of(Migrations.V1_PLAYERS), CLOCK, LOGGER).migrate(database));
        exec("INSERT INTO players VALUES ('" + A + "', 'Alpha', 1, 1)");
        restart();

        assertEquals(new MigrationResult(1, 2, List.of(2)), migrate());
        assertEquals(List.of(A + "|Alpha"), queryStrings("SELECT player_uuid || '|' || last_known_name FROM players"));
        // The migration creates no wallets: they appear when a player logs in or is paid.
        assertEquals(List.of("0"), queryStrings("SELECT count(*) FROM wallets"));
        assertEquals(List.of("0"), queryStrings("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void failedV2LeavesTheV1SchemaAndHistoryUnchanged() throws Exception {
        await(new MigrationRunner(List.of(Migrations.V1_PLAYERS), CLOCK, LOGGER).migrate(database));
        // A view named like a V2 table makes V2 fail part-way, after its first statements ran.
        exec("CREATE VIEW wallets AS SELECT 1 AS x");
        List<String> objectsBefore = schemaObjects();
        restart();

        Throwable failure = failureOf(new MigrationRunner(UP_TO_V2, CLOCK, LOGGER).migrate(database));

        assertInstanceOf(MigrationException.class, failure);
        assertTrue(failure.getMessage().startsWith("Migration V2 (Create wallets and ledger) failed and was rolled back"),
                failure.getMessage());
        assertEquals(objectsBefore, schemaObjects());
        assertEquals(List.of("1|Create players table|" + NOW.toEpochMilli()), versionRows());

        exec("DROP VIEW wallets");
        restart();
        assertEquals(new MigrationResult(1, 2, List.of(2)), migrate());
    }

    // --- ledger immutability ---

    @Test
    void ledgerEntriesCannotBeUpdatedOrDeleted() throws Exception {
        migrate();
        seedTwoWallets();
        exec(mint("t1", A, 1000, 1000));

        assertRefused("ledger entries are immutable", "UPDATE ledger_entries SET amount_minor = 1 WHERE transaction_id = 't1'");
        assertRefused("ledger entries are immutable", "DELETE FROM ledger_entries WHERE transaction_id = 't1'");
        assertEquals(List.of("t1|1000"), queryStrings("SELECT transaction_id || '|' || amount_minor FROM ledger_entries"));
    }

    @Test
    void ledgerEntryTypesCannotBeChangedOrDeleted() throws Exception {
        migrate();

        assertRefused("ledger entry types are immutable", "UPDATE ledger_entry_types SET has_from = 1 WHERE type = 'MINT'");
        assertRefused("ledger entry types are immutable", "DELETE FROM ledger_entry_types WHERE type = 'SINK'");
    }

    @ParameterizedTest
    @ValueSource(strings = {"fee", "Fee", "FE E", "FEE-1", "FEE1", "", "ABCDEFGHIJKLMNOPQRSTUVWXYZABCDEFG"})
    void typeNamesAreUpperCaseLettersAndUnderscores(String type) throws Exception {
        migrate();

        assertRefused("CHECK", "INSERT INTO ledger_entry_types VALUES ('" + type + "', 1, 0)");
    }

    @Test
    void aTypeNeedsAtLeastOneSide() throws Exception {
        migrate();

        assertRefused("CHECK", "INSERT INTO ledger_entry_types VALUES ('NONE', 0, 0)");
        assertRefused("CHECK", "INSERT INTO ledger_entry_types VALUES ('ODD', 2, 0)");
    }

    // --- entry shapes ---

    @Test
    void entriesOfEachSeededTypeAreAccepted() throws Exception {
        migrate();
        seedTwoWallets();

        exec(mint("t1", A, 1000, 1000));
        exec(entry("t2", "TRANSFER", A, B, 300, 700L, 300L));
        exec(entry("t3", "SINK", B, null, 100, 200L, null));

        assertEquals(List.of("3"), queryStrings("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void sidesMustMatchTheType() throws Exception {
        migrate();
        seedTwoWallets();

        assertRefused("does not match its type", entry("x1", "MINT", A, B, 1, 1L, 1L));
        assertRefused("does not match its type", entry("x2", "SINK", null, A, 1, null, 1L));
        assertRefused("does not match its type", entry("x3", "TRANSFER", A, null, 1, 1L, null));
        assertRefused("does not match its type", entry("x4", "TRANSFER", null, B, 1, null, 1L));
        // Unknown types fail the shape trigger before the foreign key is checked.
        assertRefused("does not match its type", entry("x5", "BONUS", null, A, 1, null, 1L));
    }

    @Test
    void generalEntryRulesAreEnforced() throws Exception {
        migrate();
        seedTwoWallets();

        assertRefused("CHECK", entry("x1", "TRANSFER", A, A, 1, 1L, 1L));
        assertRefused("CHECK", entry("x2", "TRANSFER", A, B, 1, null, 1L));
        assertRefused("CHECK", entry("x3", "MINT", null, A, 1, 5L, 1L));
        assertRefused("CHECK", entry("x4", "MINT", null, A, 0, null, 1L));
        assertRefused("CHECK", entry("x5", "MINT", null, A, -5, null, 1L));
        assertRefused("CHECK", entry("x6", "MINT", null, A, MAX + 1, null, 1L));
        assertRefused("CHECK", entry("x7", "MINT", null, A, 1, null, -1L));
        assertRefused("CHECK", entry("x8", "MINT", null, A, 1, null, MAX + 1));
        assertRefused("CHECK", "INSERT INTO ledger_entries (transaction_id, type, to_uuid, amount_minor, reason,"
                + " to_balance_after, created_at) VALUES ('" + "x".repeat(65) + "', 'MINT', '" + A + "', 1, 'r', 1, 1)");
        assertRefused("CHECK", "INSERT INTO ledger_entries (transaction_id, type, to_uuid, amount_minor, reason,"
                + " to_balance_after, created_at) VALUES ('x9', 'MINT', '" + A + "', 1, '', 1, 1)");
        assertRefused("CHECK", "INSERT INTO ledger_entries (transaction_id, type, to_uuid, amount_minor, reason,"
                + " to_balance_after, created_at) VALUES ('x10', 'MINT', '" + A + "', 1.5, 'r', 1, 1)");
        assertEquals(List.of("0"), queryStrings("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void transactionIdsAreUnique() throws Exception {
        migrate();
        seedTwoWallets();
        exec(mint("t1", A, 10, 10));

        assertRefused("UNIQUE", mint("t1", B, 20, 20));
    }

    // --- wallets ---

    @Test
    void walletBalancesStayWithinZeroAndTheMaximum() throws Exception {
        migrate();
        seedTwoWallets();

        exec("UPDATE wallets SET balance_minor = " + MAX + " WHERE player_uuid = '" + A + "'");
        assertRefused("CHECK", "UPDATE wallets SET balance_minor = -1 WHERE player_uuid = '" + A + "'");
        assertRefused("CHECK", "UPDATE wallets SET balance_minor = " + (MAX + 1) + " WHERE player_uuid = '" + A + "'");
        assertRefused("CHECK", "UPDATE wallets SET balance_minor = 1.5 WHERE player_uuid = '" + A + "'");
        assertRefused("CHECK", "UPDATE wallets SET updated_at = 0 WHERE player_uuid = '" + A + "'");
    }

    @Test
    void oneWalletPerPlayerAndOnlyForExistingPlayers() throws Exception {
        migrate();
        seedTwoWallets();

        assertRefused("UNIQUE", "INSERT INTO wallets VALUES ('" + A + "', 0, 1, 1)");
        assertRefused("FOREIGN KEY", "INSERT INTO wallets VALUES ('" + GHOST + "', 0, 1, 1)");
        assertEquals(List.of("player_uuid"), queryStrings("SELECT name FROM pragma_table_info('wallets') WHERE pk = 1"));
    }

    @Test
    void foreignKeysProtectWalletsAndPlayersThatAreReferenced() throws Exception {
        migrate();
        seedTwoWallets();
        exec(entry("t1", "TRANSFER", A, B, 0 + 1, 0L, 1L));

        assertRefused("FOREIGN KEY", mint("t2", GHOST, 1, 1));
        assertRefused("FOREIGN KEY", "DELETE FROM wallets WHERE player_uuid = '" + B + "'");
        assertRefused("FOREIGN KEY", "DELETE FROM players WHERE player_uuid = '" + A + "'");
    }

    // --- transactions and audit ---

    @Test
    void aFailingLedgerInsertRollsTheWalletUpdateBack() throws Exception {
        migrate();
        seedTwoWallets();
        exec(mint("t1", A, 1000, 1000));
        exec("UPDATE wallets SET balance_minor = 1000 WHERE player_uuid = '" + A + "'");

        CompletableFuture<Void> transfer = database.inTransaction(connection -> {
            run(connection, "UPDATE wallets SET balance_minor = balance_minor + 50 WHERE player_uuid = '" + B + "'");
            run(connection, mint("t1", B, 50, 50)); // duplicate ID
            return null;
        });

        Throwable failure = failureOf(transfer);
        assertTrue(rootMessage(failure).contains("UNIQUE"), rootMessage(failure));
        assertEquals(List.of("0"), queryStrings("SELECT balance_minor FROM wallets WHERE player_uuid = '" + B + "'"));
        assertFalse(database.isFailed());
    }

    @Test
    void auditQueriesFindNoMismatchAfterConsistentEntries() throws Exception {
        migrate();
        seedTwoWallets();
        database.inTransaction(connection -> {
            run(connection, "UPDATE wallets SET balance_minor = 1000 WHERE player_uuid = '" + A + "'");
            run(connection, mint("sys:wallet-init:" + A, A, 1000, 1000));
            run(connection, "UPDATE wallets SET balance_minor = 700 WHERE player_uuid = '" + A + "'");
            run(connection, "UPDATE wallets SET balance_minor = 300 WHERE player_uuid = '" + B + "'");
            run(connection, entry("t2", "TRANSFER", A, B, 300, 700L, 300L));
            run(connection, "UPDATE wallets SET balance_minor = 200 WHERE player_uuid = '" + B + "'");
            run(connection, entry("t3", "SINK", B, null, 100, 200L, null));
            return null;
        }).get(WAIT_SECONDS, TimeUnit.SECONDS);

        assertEquals(List.of("0"), queryStrings("SELECT count(*) FROM wallets w WHERE w.balance_minor <>"
                + " (SELECT coalesce(sum(amount_minor), 0) FROM ledger_entries WHERE to_uuid = w.player_uuid)"
                + " - (SELECT coalesce(sum(amount_minor), 0) FROM ledger_entries WHERE from_uuid = w.player_uuid)"));
        // Shape-based supply: rows without a payer create money, rows without a receiver remove it.
        assertEquals(List.of("0"), queryStrings("SELECT (SELECT sum(balance_minor) FROM wallets)"
                + " - ((SELECT coalesce(sum(amount_minor), 0) FROM ledger_entries WHERE from_uuid IS NULL)"
                + " - (SELECT coalesce(sum(amount_minor), 0) FROM ledger_entries WHERE to_uuid IS NULL))"));
    }

    // --- a later migration adding a type ---

    @Test
    void aLaterMigrationCanAddATypeWithoutRebuildingATable() throws Exception {
        Migration v3 = Migration.ofStatements(3, "Add FEE ledger entry type",
                "INSERT INTO ledger_entry_types (type, has_from, has_to) VALUES ('FEE', 1, 0)");
        migrate();
        seedTwoWallets();
        assertRefused("does not match its type", entry("f0", "FEE", A, null, 1, 0L, null));
        List<String> tablesBefore = tableDefinitions();
        restart();

        List<Migration> withV3 = new ArrayList<>(UP_TO_V2);
        withV3.add(v3);
        assertEquals(new MigrationResult(2, 3, List.of(3)),
                await(new MigrationRunner(withV3, CLOCK, LOGGER).migrate(database)));

        exec(entry("f1", "FEE", A, null, 1, 0L, null));
        assertRefused("does not match its type", entry("f2", "FEE", null, A, 1, null, 1L));
        assertEquals(tablesBefore, tableDefinitions());
    }

    // --- helpers ---

    private void seedTwoWallets() throws Exception {
        exec("INSERT INTO players VALUES ('" + A + "', 'Alpha', 1, 1)");
        exec("INSERT INTO players VALUES ('" + B + "', 'Beta', 1, 1)");
        exec("INSERT INTO wallets VALUES ('" + A + "', 0, 1, 1)");
        exec("INSERT INTO wallets VALUES ('" + B + "', 0, 1, 1)");
    }

    private static String mint(String id, String to, long amount, long toAfter) {
        return entry(id, "MINT", null, to, amount, null, toAfter);
    }

    private static String entry(String id, String type, String from, String to, long amount, Long fromAfter, Long toAfter) {
        return "INSERT INTO ledger_entries (transaction_id, type, from_uuid, to_uuid, amount_minor, reason,"
                + " from_balance_after, to_balance_after, created_at) VALUES ('" + id + "', '" + type + "', "
                + quote(from) + ", " + quote(to) + ", " + amount + ", 'test.entry', " + fromAfter + ", " + toAfter + ", 1)";
    }

    private static String quote(String value) {
        return value == null ? "NULL" : "'" + value + "'";
    }

    private MigrationResult migrate() throws Exception {
        return await(new MigrationRunner(UP_TO_V2, CLOCK, LOGGER).migrate(database));
    }

    private void restart() throws Exception {
        database.close();
        database = new DatabaseManager(file, LOGGER);
        await(database.open());
    }

    private void exec(String sql) throws Exception {
        await(database.submit(connection -> {
            run(connection, sql);
            return null;
        }));
    }

    private static void run(java.sql.Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    private void assertRefused(String expected, String sql) {
        Throwable failure = failureOf(database.submit(connection -> {
            run(connection, sql);
            return null;
        }));
        assertInstanceOf(DatabaseException.class, failure);
        String message = rootMessage(failure);
        assertTrue(message.contains(expected), "expected \"" + expected + "\" in: " + message);
    }

    private List<String> schemaObjects() throws Exception {
        return queryStrings("SELECT type || '|' || name FROM sqlite_master"
                + " WHERE name NOT LIKE 'sqlite\\_%' ESCAPE '\\' ORDER BY type, name");
    }

    private List<String> tableDefinitions() throws Exception {
        return queryStrings("SELECT name || '|' || sql FROM sqlite_master WHERE type = 'table' ORDER BY name");
    }

    private List<String> versionRows() throws Exception {
        return queryStrings("SELECT version || '|' || description || '|' || applied_at FROM schema_version ORDER BY version");
    }

    private List<String> queryStrings(String sql) throws Exception {
        return await(database.submit(connection -> {
            List<String> values = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql);
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    values.add(result.getString(1));
                }
            }
            return values;
        }));
    }

    private static String rootMessage(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return String.valueOf(cause.getMessage());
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
