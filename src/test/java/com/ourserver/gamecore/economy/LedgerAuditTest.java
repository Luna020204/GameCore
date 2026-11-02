package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.database.DatabaseException;
import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.Migration;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.ourserver.gamecore.economy.EconomyTestDatabase.LOGGER;
import static com.ourserver.gamecore.economy.EconomyTestDatabase.await;
import static com.ourserver.gamecore.economy.EconomyTestDatabase.rootFailure;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link LedgerAudit} on real, migrated SQLite databases in a temporary folder. */
class LedgerAuditTest {

    private static final UUID A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID C = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final long NOW = Instant.parse("2026-11-01T12:00:00Z").toEpochMilli();
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC);
    private static final long GRANT = 500;
    private static final Reason PAY = Reason.of("test.pay");
    // Enough wallets at the maximum balance for their sum to pass Long.MAX_VALUE.
    private static final int OVERFLOWING_WALLETS = (int) (Long.MAX_VALUE / Money.MAX_MINOR) + 1;

    @TempDir
    Path tempDir;

    private EconomyTestDatabase db;
    private DatabaseManager other;

    @BeforeEach
    void open() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        db.addPlayer(A);
        db.addPlayer(B);
        db.addPlayer(C);
    }

    @AfterEach
    void close() {
        if (db != null) {
            db.close();
        }
        if (other != null) {
            other.close();
        }
    }

    // --- consistent data ---

    @Test
    void anEmptyEconomyPasses() throws Exception {
        AuditReport report = audit();

        assertEquals(AuditReport.Result.PASS, report.result());
        assertTrue(report.passed());
        assertEquals(0, report.walletCount());
        assertEquals(0, report.entryCount());
        assertEquals(new AuditReport.Supply(AuditReport.Result.PASS, OptionalLong.of(0), OptionalLong.of(0)), report.supply());
        assertEquals(new AuditReport.InitialGrants(0, OptionalLong.of(0)), report.initialGrants());
        assertEquals(Map.of(), report.countsByType());
    }

    @Test
    void walletsWithoutEntriesFromAZeroStartingBalancePass() throws Exception {
        WalletProvisioner provisioner = new WalletProvisioner(new EconomySettings(0));
        for (UUID owner : List.of(A, B)) {
            db.inTransaction(connection -> provisioner.ensureWallet(connection, owner, NOW));
        }

        AuditReport report = audit();

        assertEquals(AuditReport.Result.PASS, report.result());
        assertEquals(2, report.walletCount());
        assertEquals(0, report.entryCount());
        assertEquals(new AuditReport.InitialGrants(0, OptionalLong.of(0)), report.initialGrants());
    }

    @Test
    void newWalletsWithAPositiveStartingBalancePass() throws Exception {
        WalletProvisioner provisioner = new WalletProvisioner(new EconomySettings(GRANT));
        for (UUID owner : List.of(A, B)) {
            db.inTransaction(connection -> provisioner.ensureWallet(connection, owner, NOW));
        }

        AuditReport report = audit();

        assertEquals(AuditReport.Result.PASS, report.result());
        assertEquals(new AuditReport.InitialGrants(2, OptionalLong.of(2 * GRANT)), report.initialGrants());
        assertEquals(OptionalLong.of(2 * GRANT), report.supply().walletTotalMinor());
        assertEquals(Map.of("MINT", 2L), report.countsByType());
    }

    @Test
    void mintSinkAndTransferPass() throws Exception {
        WalletService service = service(0);

        applied(service.mint(TransactionId.of("m1"), A, Money.ofMinor(1_000), PAY));
        assertEquals(AuditReport.Result.PASS, audit().result());
        applied(service.sink(TransactionId.of("s1"), A, Money.ofMinor(300), PAY));
        assertEquals(AuditReport.Result.PASS, audit().result());
        applied(service.transfer(TransactionId.of("t1"), A, B, Money.ofMinor(200), PAY));

        AuditReport report = audit();
        assertEquals(AuditReport.Result.PASS, report.result());
        // The transfer moved money without changing the supply: 1000 created, 300 removed.
        assertEquals(OptionalLong.of(700), report.supply().ledgerSupplyMinor());
        assertEquals(OptionalLong.of(700), report.supply().walletTotalMinor());
        assertEquals(Map.of("MINT", 1L, "SINK", 1L, "TRANSFER", 1L), report.countsByType());
    }

    @Test
    void manyPlayersAndTransactionsPassAndStillPassAfterARestart() throws Exception {
        WalletService service = service(GRANT);
        UUID[] players = {A, B, C};
        for (int i = 0; i < 30; i++) {
            UUID from = players[i % 3];
            UUID to = players[(i + 1) % 3];
            await(service.transfer(TransactionId.of("t" + i), from, to, Money.ofMinor(10 + i), PAY));
            if (i % 5 == 0) {
                await(service.mint(TransactionId.of("m" + i), to, Money.ofMinor(7), PAY));
                await(service.sink(TransactionId.of("s" + i), from, Money.ofMinor(3), PAY));
            }
        }
        AuditReport before = audit();

        db = db.restart();
        AuditReport after = audit();

        assertEquals(AuditReport.Result.PASS, before.result());
        assertEquals(before, after);
        assertEquals(3, after.walletCount());
        assertEquals(3, after.initialGrants().count());
        assertEquals(Long.parseLong(db.queryStrings("SELECT count(*) FROM ledger_entries").getFirst()), after.entryCount());
    }

    @Test
    void reusingExistingWalletsPasses() throws Exception {
        WalletProvisioner provisioner = new WalletProvisioner(new EconomySettings(GRANT));
        db.login(provisioner, A, B);
        WalletService service = new WalletService(db.database, provisioner, CLOCK);
        applied(service.transfer(TransactionId.of("t1"), A, B, Money.ofMinor(100), PAY));
        for (int i = 0; i < 3; i++) {
            db.inTransaction(connection -> provisioner.ensureWallet(connection, A, NOW));
        }
        applied(service.transfer(TransactionId.of("t2"), B, A, Money.ofMinor(50), PAY));

        AuditReport report = audit();

        assertEquals(AuditReport.Result.PASS, report.result());
        assertEquals(2, report.initialGrants().count());
    }

    @Test
    void anEntryTypeThisVersionDoesNotKnowIsCountedByItsShape() throws Exception {
        WalletService service = service(0);
        applied(service.mint(TransactionId.of("m1"), A, Money.ofMinor(100), PAY));
        // A later version's fee: a payer and no receiver, so it removes money like a sink.
        db.exec("INSERT INTO ledger_entry_types VALUES ('FEE', 1, 0)");
        insertEntry("fee1", "FEE", A, null, 30, "test.fee", 70L, null);
        setBalance(A, 70);

        AuditReport report = audit();

        assertEquals(AuditReport.Result.PASS, report.result());
        assertEquals(Map.of("MINT", 1L, "FEE", 1L), report.countsByType());
        assertEquals(OptionalLong.of(70), report.supply().ledgerSupplyMinor());
    }

    // --- mismatches ---

    @Test
    void aBalanceThatDiffersFromItsEntriesIsAMismatch() throws Exception {
        applied(service(GRANT).mint(TransactionId.of("m1"), A, Money.ofMinor(100), PAY));
        setBalance(A, GRANT + 100 + 1);

        AuditReport report = audit();

        assertEquals(AuditReport.Result.MISMATCH, report.result());
        assertFalse(report.passed());
        assertEquals(List.of(new AuditReport.WalletMismatch(A.toString(), true, GRANT + 101, GRANT + 100)),
                report.walletMismatches());
        assertEquals(1, report.walletMismatchCount());
        assertEquals(AuditReport.Result.MISMATCH, report.supply().result());
    }

    @Test
    void wrongWalletsAreFoundEvenWhenTheTotalIsRight() throws Exception {
        WalletService service = service(GRANT);
        applied(service.transfer(TransactionId.of("t1"), A, B, Money.ofMinor(100), PAY));
        // 100 moved from B's balance to A's: the total is unchanged.
        setBalance(A, GRANT - 100 + 100);
        setBalance(B, GRANT + 100 - 100);

        AuditReport report = audit();

        assertEquals(AuditReport.Result.MISMATCH, report.result());
        assertEquals(AuditReport.Result.PASS, report.supply().result());
        assertEquals(2, report.walletMismatchCount());
        assertEquals(2, report.balanceAfterMismatchCount());
    }

    @Test
    void aLatestEntryThatRecordsAnotherBalanceIsAMismatch() throws Exception {
        applied(service(0).mint(TransactionId.of("m1"), A, Money.ofMinor(100), PAY));
        // The amounts add up, but the entry claims a balance the wallet never had.
        insertEntry("m2", "MINT", null, A, 50, "test.pay", null, 999L);
        setBalance(A, 150);

        AuditReport report = audit();

        assertEquals(AuditReport.Result.MISMATCH, report.result());
        assertEquals(0, report.walletMismatchCount());
        assertEquals(AuditReport.Result.PASS, report.supply().result());
        long entryId = Long.parseLong(db.queryStrings("SELECT entry_id FROM ledger_entries WHERE transaction_id = 'm2'")
                .getFirst());
        assertEquals(List.of(new AuditReport.BalanceAfterMismatch(A.toString(), entryId, 999, 150)),
                report.balanceAfterMismatches());
    }

    @Test
    void aWalletWithBalanceButNoEntriesIsAMismatch() throws Exception {
        db.inTransaction(connection -> new WalletProvisioner(new EconomySettings(0)).ensureWallet(connection, A, NOW));
        setBalance(A, 25);

        AuditReport report = audit();

        assertEquals(AuditReport.Result.MISMATCH, report.result());
        assertEquals(List.of(new AuditReport.WalletMismatch(A.toString(), true, 25, 0)), report.walletMismatches());
        // No entry, so there is no recorded balance to compare.
        assertEquals(0, report.balanceAfterMismatchCount());
    }

    // --- overflow ---

    @Test
    void walletBalancesTooLargeToAddUpMakeTheSupplyUnverifiable() throws Exception {
        // Every wallet holds the maximum with no entries behind it: each is a mismatch, and their
        // sum does not fit in a long.
        addWallets(OVERFLOWING_WALLETS, Money.MAX_MINOR, false);

        AuditReport report = audit();

        assertEquals(AuditReport.Result.UNVERIFIABLE, report.supply().result());
        assertEquals(OptionalLong.empty(), report.supply().walletTotalMinor());
        assertEquals(OptionalLong.of(0), report.supply().ledgerSupplyMinor());
        // A definite mismatch outranks the unverifiable total.
        assertEquals(AuditReport.Result.MISMATCH, report.result());
        assertEquals(OVERFLOWING_WALLETS, report.walletMismatchCount());
        assertEquals(AuditReport.MAX_LISTED, report.walletMismatches().size());
    }

    @Test
    void aLedgerTooLargeToAddUpIsUnverifiableNotPassed() throws Exception {
        // Consistent wallet by wallet, but the money created does not fit in a long.
        addWallets(OVERFLOWING_WALLETS, Money.MAX_MINOR, true);

        AuditReport report = audit();

        assertEquals(AuditReport.Result.UNVERIFIABLE, report.result());
        assertEquals(new AuditReport.Supply(AuditReport.Result.UNVERIFIABLE, OptionalLong.empty(), OptionalLong.empty()),
                report.supply());
        assertEquals(0, report.walletMismatchCount());
        assertEquals(0, report.balanceAfterMismatchCount());
        assertEquals(0, report.unverifiableWalletCount());
        assertEquals(OVERFLOWING_WALLETS, report.entryCount());
    }

    // --- failures and read-only ---

    @Test
    void aDatabaseThatCannotBeReadFailsTheAudit() throws Exception {
        Migration v1 = Migrations.all().getFirst();
        assertEquals(1, v1.version());
        other = new DatabaseManager(tempDir.resolve("v1.db"), LOGGER);
        await(other.open());
        await(new MigrationRunner(List.of(v1), CLOCK, LOGGER).migrate(other));

        CompletableFuture<AuditReport> audit = new LedgerAudit(other).run();

        assertInstanceOf(DatabaseException.class,
                assertThrows(java.util.concurrent.ExecutionException.class,
                        () -> audit.get(EconomyTestDatabase.WAIT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)).getCause());
        assertFalse(other.isFailed());
    }

    @Test
    void aClosedDatabaseFailsTheAudit() {
        db.close();

        CompletableFuture<AuditReport> audit = new LedgerAudit(db.database).run();

        assertInstanceOf(IllegalStateException.class, rootFailure(audit));
        db = null;
    }

    @Test
    void theAuditChangesNothingWhetherItPassesOrNot() throws Exception {
        WalletService service = service(GRANT);
        applied(service.transfer(TransactionId.of("t1"), A, B, Money.ofMinor(100), PAY));
        List<String> before = snapshot();

        assertEquals(AuditReport.Result.PASS, audit().result());
        assertEquals(before, snapshot());

        setBalance(B, 1);
        List<String> broken = snapshot();
        assertEquals(AuditReport.Result.MISMATCH, audit().result());
        assertEquals(broken, snapshot());
    }

    @Test
    void theDatabaseIsRequired() {
        assertThrows(NullPointerException.class, () -> new LedgerAudit(null));
    }

    @Test
    void theReportCannotBeChangedAfterwards() throws Exception {
        applied(service(GRANT).mint(TransactionId.of("m1"), A, Money.ofMinor(1), PAY));
        AuditReport report = audit();

        assertThrows(UnsupportedOperationException.class, () -> report.walletMismatches().clear());
        assertThrows(UnsupportedOperationException.class, () -> report.countsByType().put("X", 1L));
    }

    // --- helpers ---

    private AuditReport audit() throws Exception {
        return await(new LedgerAudit(db.database).run());
    }

    // The three players have logged in with this starting balance, so they all have wallets.
    private WalletService service(long startingBalanceMinor) throws Exception {
        WalletProvisioner provisioner = new WalletProvisioner(new EconomySettings(startingBalanceMinor));
        db.login(provisioner, A, B, C);
        return new WalletService(db.database, provisioner, CLOCK);
    }

    private static void applied(CompletableFuture<WalletResult> result) throws Exception {
        assertInstanceOf(WalletResult.Applied.class, await(result));
    }

    // Test databases only: balances are changed behind the service's back to build broken states.
    private void setBalance(UUID owner, long balanceMinor) throws Exception {
        db.exec("UPDATE wallets SET balance_minor = " + balanceMinor + " WHERE player_uuid = '" + owner + "'");
    }

    private void insertEntry(String id, String type, UUID from, UUID to, long amount, String reason,
                             Long fromAfter, Long toAfter) throws Exception {
        db.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("INSERT INTO ledger_entries"
                    + " (transaction_id, type, from_uuid, to_uuid, amount_minor, reason, from_balance_after,"
                    + " to_balance_after, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                statement.setString(1, id);
                statement.setString(2, type);
                statement.setObject(3, from == null ? null : from.toString());
                statement.setObject(4, to == null ? null : to.toString());
                statement.setLong(5, amount);
                statement.setString(6, reason);
                statement.setObject(7, fromAfter);
                statement.setObject(8, toAfter);
                statement.setLong(9, NOW);
                statement.executeUpdate();
            }
            return null;
        });
    }

    // Accounts and wallets holding balanceMinor each, optionally with the MINT entries that explain them.
    private void addWallets(int count, long balanceMinor, boolean withEntries) throws Exception {
        db.inTransaction(connection -> {
            for (int i = 0; i < count; i++) {
                String owner = new UUID(0x5555555555554555L, 0x8000000000000000L | i).toString();
                run(connection, "INSERT INTO players VALUES (?, ?, 1, 1)", owner, "w" + i);
                run(connection, "INSERT INTO wallets VALUES (?, ?, 1, 1)", owner, balanceMinor);
                if (withEntries) {
                    run(connection, "INSERT INTO ledger_entries (transaction_id, type, to_uuid, amount_minor, reason,"
                            + " to_balance_after, created_at) VALUES (?, 'MINT', ?, ?, 'test.pay', ?, 1)",
                            "big" + i, owner, balanceMinor, balanceMinor);
                }
            }
            return null;
        });
    }

    private static void run(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                statement.setObject(i + 1, values[i]);
            }
            statement.executeUpdate();
        }
    }

    private List<String> snapshot() throws Exception {
        return List.of(
                String.join(";", db.queryStrings("SELECT player_uuid || ':' || balance_minor || ':' || updated_at"
                        + " FROM wallets ORDER BY player_uuid")),
                String.join(";", db.queryStrings("SELECT entry_id || ':' || transaction_id || ':' || amount_minor"
                        + " FROM ledger_entries ORDER BY entry_id")),
                String.join(";", db.queryStrings("SELECT type FROM ledger_entry_types ORDER BY type")));
    }
}
