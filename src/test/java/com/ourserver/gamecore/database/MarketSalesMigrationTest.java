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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The production migration V3 (market sales, GC-202) against a real SQLite file. */
class MarketSalesMigrationTest {

    private static final Logger LOGGER = Logger.getLogger(MarketSalesMigrationTest.class.getName());
    private static final long WAIT_SECONDS = 10;
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String A = "11111111-1111-4111-8111-111111111111";
    private static final long MAX_RAW = 1_000_000_000_000L;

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

    @Test
    void productionListAddsV3RightAfterV2() {
        List<Migration> production = Migrations.all();

        assertEquals(3, production.get(2).version());
        assertEquals("Create market sales", production.get(2).description());
        assertEquals(MAX_RAW, Migrations.MAX_RAW_QUANTITY);
    }

    @Test
    void newDatabaseAppliesAllThreeVersions() throws Exception {
        assertEquals(new MigrationResult(0, 11, List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)), migrate());

        assertEquals(List.of("index|market_sales_resource_time", "table|market_sales", "trigger|market_sales_no_update"),
                queryStrings("SELECT type || '|' || name FROM sqlite_master WHERE name LIKE 'market_sales%'"
                        + " AND name NOT LIKE 'sqlite_%' ORDER BY type, name"));
    }

    @Test
    void v2DatabaseIsUpgradedAndKeepsItsWalletsAndLedger() throws Exception {
        await(new MigrationRunner(List.of(Migrations.V1_PLAYERS, Migrations.V2_WALLETS_AND_LEDGER), CLOCK, LOGGER)
                .migrate(database));
        seedPaidSale("t1");
        restart();

        assertEquals(new MigrationResult(2, 11, List.of(3, 4, 5, 6, 7, 8, 9, 10, 11)), migrate());
        assertEquals(List.of("t1"), queryStrings("SELECT transaction_id FROM ledger_entries"));
        assertEquals(List.of("0"), queryStrings("SELECT count(*) FROM market_sales"));
    }

    @Test
    void aSaleOfAPaidTransactionIsStoredAndSurvivesRestart() throws Exception {
        migrate();
        seedPaidSale("t1");
        exec(sale("t1", "iron", 640, 5));
        exec(sale("t1", "gold", 64, 5));
        restart();

        assertEquals(new MigrationResult(11, 11, List.of()), migrate());
        assertEquals(List.of("t1|gold|64|5", "t1|iron|640|5"), queryStrings(
                "SELECT transaction_id || '|' || resource || '|' || raw_quantity || '|' || sold_at"
                        + " FROM market_sales ORDER BY resource"));
    }

    @Test
    void aSaleWithoutALedgerEntryIsRefused() throws Exception {
        migrate();

        assertRefused("FOREIGN KEY", sale("unpaid", "iron", 1, 1));
    }

    @Test
    void theSameResourceTwiceInOneTransactionIsRefused() throws Exception {
        migrate();
        seedPaidSale("t1");
        exec(sale("t1", "iron", 1, 1));

        assertRefused("UNIQUE", sale("t1", "iron", 2, 1));
    }

    @Test
    void rawQuantityMustBeOneToTheMaximum() throws Exception {
        migrate();
        seedPaidSale("t1");
        exec(sale("t1", "iron", MAX_RAW, 1));

        assertRefused("CHECK", sale("t1", "gold", 0, 1));
        assertRefused("CHECK", sale("t1", "gold", -1, 1));
        assertRefused("CHECK", sale("t1", "gold", MAX_RAW + 1, 1));
        // A numeric string like '5' is converted to an integer by the column's affinity; these are not.
        assertRefused("CHECK", "INSERT INTO market_sales (transaction_id, resource, raw_quantity, sold_at)"
                + " VALUES ('t1', 'gold', 'five', 1)");
        assertRefused("CHECK", "INSERT INTO market_sales (transaction_id, resource, raw_quantity, sold_at)"
                + " VALUES ('t1', 'gold', 2.5, 1)");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Iron", "iron ore", "iron-ore", "iron1", "abcdefghijklmnopqrstuvwxyzabcdefg"})
    void resourceCodesAreLowercaseLettersAndUnderscores(String resource) throws Exception {
        migrate();
        seedPaidSale("t1");

        assertRefused("CHECK", sale("t1", resource, 1, 1));
    }

    @Test
    void soldAtMustBeANonNegativeInteger() throws Exception {
        migrate();
        seedPaidSale("t1");

        assertRefused("CHECK", sale("t1", "iron", 1, -1));
        assertRefused("CHECK", "INSERT INTO market_sales (transaction_id, resource, raw_quantity, sold_at)"
                + " VALUES ('t1', 'iron', 1, 'now')");
    }

    @Test
    void salesCannotBeUpdatedButOldOnesCanBeDeleted() throws Exception {
        migrate();
        seedPaidSale("t1");
        exec(sale("t1", "iron", 10, 1));

        assertRefused("market sales are immutable", "UPDATE market_sales SET raw_quantity = 20");
        exec("DELETE FROM market_sales WHERE sold_at <= 1");
        assertEquals(List.of("0"), queryStrings("SELECT count(*) FROM market_sales"));
    }

    // --- helpers ---

    private void seedPaidSale(String transactionId) throws Exception {
        exec("INSERT OR IGNORE INTO players VALUES ('" + A + "', 'Alpha', 1, 1)");
        exec("INSERT OR IGNORE INTO wallets VALUES ('" + A + "', 0, 1, 1)");
        exec("INSERT INTO ledger_entries (transaction_id, type, from_uuid, to_uuid, amount_minor, reason,"
                + " from_balance_after, to_balance_after, created_at) VALUES ('" + transactionId + "', 'MINT', NULL, '"
                + A + "', 100, 'test.sale', NULL, 100, 1)");
    }

    private static String sale(String transactionId, String resource, long rawQuantity, long soldAt) {
        return "INSERT INTO market_sales (transaction_id, resource, raw_quantity, sold_at) VALUES ('"
                + transactionId + "', '" + resource + "', " + rawQuantity + ", " + soldAt + ")";
    }

    private void assertRefused(String expectedMessagePart, String sql) {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> database.submit(connection -> {
                    try (PreparedStatement statement = connection.prepareStatement(sql)) {
                        statement.execute();
                    }
                    return null;
                }).get(WAIT_SECONDS, TimeUnit.SECONDS));
        Throwable cause = e;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        assertTrue(String.valueOf(cause.getMessage()).contains(expectedMessagePart), cause.getMessage());
    }

    private MigrationResult migrate() throws Exception {
        return await(new MigrationRunner(Migrations.all(), CLOCK, LOGGER).migrate(database));
    }

    private void restart() throws Exception {
        database.close();
        database = new DatabaseManager(file, LOGGER);
        await(database.open());
    }

    private void exec(String sql) throws Exception {
        await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.execute();
            }
            return null;
        }));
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

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }
}
