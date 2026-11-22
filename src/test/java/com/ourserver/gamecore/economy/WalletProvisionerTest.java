package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.economy.WalletProvisioning.Provisioned;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.ourserver.gamecore.economy.EconomyTestDatabase.await;
import static com.ourserver.gamecore.economy.EconomyTestDatabase.rootFailure;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link WalletProvisioner} on a real, migrated SQLite database, inside the caller's transactions. */
class WalletProvisionerTest {

    private static final UUID A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID GHOST = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final long NOW = Instant.parse("2026-11-01T12:00:00Z").toEpochMilli();
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC);
    private static final long GRANT = 500;
    private static final Reason PAY = Reason.of("test.pay");

    @TempDir
    Path tempDir;

    private EconomyTestDatabase db;

    @BeforeEach
    void open() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        db.addPlayer(A);
        db.addPlayer(B);
    }

    @AfterEach
    void close() throws Exception {
        assertEquals(0, db.walletsOutOfBalance());
        assertEquals(0, db.supplyDifference());
        assertFalse(db.database.isFailed());
        db.close();
    }

    // --- starting balance 0 ---

    @Test
    void aZeroStartingBalanceCreatesOneEmptyWallet() throws Exception {
        Provisioned.Created created = assertInstanceOf(Provisioned.Created.class, ensure(provisioner(0), A));

        assertEquals(A, created.wallet().owner());
        assertEquals(Money.ZERO, created.wallet().balance());
        assertEquals(NOW, created.wallet().createdAt());
        assertEquals(1, count("SELECT count(*) FROM wallets"));
    }

    @Test
    void aZeroStartingBalanceWritesNoLedgerEntry() throws Exception {
        Provisioned.Created created = assertInstanceOf(Provisioned.Created.class, ensure(provisioner(0), A));
        assertInstanceOf(Provisioned.Existing.class, ensure(provisioner(0), A));

        assertEquals(Optional.empty(), created.initialGrant());
        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));
        assertEquals(1, count("SELECT count(*) FROM wallets"));
    }

    // --- positive starting balance ---

    @Test
    void aPositiveStartingBalanceIsPaidInFull() throws Exception {
        Provisioned.Created created = assertInstanceOf(Provisioned.Created.class, ensure(provisioner(GRANT), A));

        assertEquals(Money.ofMinor(GRANT), created.wallet().balance());
        assertEquals(Money.ofMinor(GRANT), balance(A));
    }

    @Test
    void aPositiveStartingBalanceWritesOneMintWithTheWalletInitId() throws Exception {
        Provisioned.Created created = assertInstanceOf(Provisioned.Created.class, ensure(provisioner(GRANT), A));

        LedgerEntry grant = created.initialGrant().orElseThrow();
        assertEquals("sys:wallet-init:" + A, grant.transactionId().value());
        assertEquals(Optional.of(LedgerEntryType.MINT), grant.type().known());
        assertEquals(Optional.empty(), grant.from());
        assertEquals(Optional.of(A), grant.to());
        assertEquals(Money.ofMinor(GRANT), grant.amount());
        assertEquals("wallet.initial", grant.reason().code());
        assertEquals(OptionalLong.of(GRANT), grant.toBalanceAfter());
        assertEquals(NOW, grant.createdAt());
        assertEquals(1, grants());
        assertEquals(List.of("sys:wallet-init:" + A), db.queryStrings("SELECT transaction_id FROM ledger_entries"));
    }

    @Test
    void anExistingWalletIsReturnedWithoutAnotherGrant() throws Exception {
        WalletProvisioner provisioner = provisioner(GRANT);
        ensure(provisioner, A);

        Provisioned.Existing existing = assertInstanceOf(Provisioned.Existing.class, ensure(provisioner, A));

        assertEquals(Money.ofMinor(GRANT), existing.wallet().balance());
        assertEquals(1, grants());
    }

    @Test
    void aChangedStartingBalanceIsNotPaidToExistingWallets() throws Exception {
        ensure(provisioner(GRANT), A);

        Provisioned.Existing existing = assertInstanceOf(Provisioned.Existing.class, ensure(provisioner(9_999), A));

        assertEquals(Money.ofMinor(GRANT), existing.wallet().balance());
        assertEquals(1, grants());
        // Only wallets created after the change get the new amount.
        assertEquals(Money.ofMinor(9_999), assertInstanceOf(Provisioned.Created.class,
                ensure(provisioner(9_999), B)).wallet().balance());
    }

    @Test
    void anOlderAccountGetsTheGrantWhenItsWalletIsFirstCreated() throws Exception {
        // Accounts recorded before wallets existed have no wallet until one is first needed.
        UUID veteran = UUID.fromString("44444444-4444-4444-8444-444444444444");
        db.exec("INSERT INTO players VALUES ('" + veteran + "', 'veteran', 1000, 2000)");

        Provisioned.Created created = assertInstanceOf(Provisioned.Created.class, ensure(provisioner(GRANT), veteran));

        assertEquals(Money.ofMinor(GRANT), created.wallet().balance());
        assertEquals(NOW, created.wallet().createdAt());
        assertTrue(created.initialGrant().isPresent());
    }

    @Test
    void differentPlayersGetSeparateWallets() throws Exception {
        WalletProvisioner provisioner = provisioner(GRANT);

        assertInstanceOf(Provisioned.Created.class, ensure(provisioner, A));
        assertInstanceOf(Provisioned.Created.class, ensure(provisioner, B));

        assertEquals(Money.ofMinor(GRANT), balance(A));
        assertEquals(Money.ofMinor(GRANT), balance(B));
        assertEquals(2, count("SELECT count(*) FROM wallets"));
        assertEquals(2, grants());
    }

    // --- refusals and invariants ---

    @Test
    void aUuidWithoutAnAccountGetsNoWallet() throws Exception {
        assertInstanceOf(Provisioned.UnknownPlayer.class, ensure(provisioner(GRANT), GHOST));

        assertEquals(0, count("SELECT count(*) FROM wallets"));
    }

    @Test
    void aUuidWithoutAnAccountGetsNoLedgerEntry() throws Exception {
        assertInstanceOf(Provisioned.UnknownPlayer.class, ensure(provisioner(GRANT), GHOST));
        assertInstanceOf(Provisioned.UnknownPlayer.class, ensure(provisioner(0), GHOST));

        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void aGrantIdAlreadyInTheLedgerRollsTheNewWalletBack() throws Exception {
        ensure(provisioner(GRANT), B);
        // The ledger claims A's grant ID is taken while A has no wallet: a contradiction the
        // foreign keys normally prevent, so it is simulated by answering with B's grant entry.
        LedgerRepository contradicting = new DelegatingLedger() {
            @Override
            public Optional<LedgerEntry> findByTransactionId(Connection connection, TransactionId id) throws SQLException {
                return id.equals(TransactionId.walletInit(A))
                        ? super.findByTransactionId(connection, TransactionId.walletInit(B))
                        : super.findByTransactionId(connection, id);
            }
        };
        for (long grant : new long[] {GRANT, 0}) {
            WalletProvisioner provisioner = new WalletProvisioner(new EconomySettings(grant), new SqliteWalletRepository(),
                    contradicting);

            IllegalStateException e = assertInstanceOf(IllegalStateException.class, rootFailure(start(provisioner, A)));

            assertTrue(e.getMessage().contains("sys:wallet-init:" + A), e.getMessage());
            assertEquals(Optional.empty(), wallet(A));
            assertEquals(1, grants());
        }
    }

    @Test
    void aFailedGrantEntryRollsTheNewWalletBack() throws Exception {
        LedgerRepository failing = new DelegatingLedger() {
            @Override
            public LedgerEntry insert(Connection connection, NewLedgerEntry entry) throws SQLException {
                throw new SQLException("ledger insert fails (test)");
            }
        };
        WalletProvisioner provisioner = new WalletProvisioner(new EconomySettings(GRANT), new SqliteWalletRepository(),
                failing);

        assertEquals("ledger insert fails (test)", rootFailure(start(provisioner, A)).getMessage());

        assertEquals(Optional.empty(), wallet(A));
        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));
        // The next attempt creates the wallet and pays exactly once.
        assertInstanceOf(Provisioned.Created.class, ensure(provisioner(GRANT), A));
        assertEquals(1, grants());
    }

    @Test
    void aFailedCreditLeavesNoPartialWallet() throws Exception {
        WalletRepository failing = new DelegatingWallets() {
            @Override
            public boolean credit(Connection connection, UUID owner, Money amount, long now) throws SQLException {
                throw new SQLException("credit fails (test)");
            }
        };
        WalletProvisioner provisioner = new WalletProvisioner(new EconomySettings(GRANT), failing,
                new SqliteLedgerRepository());

        assertEquals("credit fails (test)", rootFailure(start(provisioner, A)).getMessage());

        assertEquals(0, count("SELECT count(*) FROM wallets"));
        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void theMaximumStartingBalanceIsPaidInFull() throws Exception {
        Provisioned.Created created = assertInstanceOf(Provisioned.Created.class,
                ensure(provisioner(Money.MAX_MINOR), A));

        assertEquals(Money.ofMinor(Money.MAX_MINOR), created.wallet().balance());
        assertEquals(OptionalLong.of(Money.MAX_MINOR), created.initialGrant().orElseThrow().toBalanceAfter());
    }

    @Test
    void repeatedCallsNeverResetTheBalance() throws Exception {
        WalletProvisioner provisioner = provisioner(GRANT);
        ensure(provisioner, A);
        WalletService service = new WalletService(db.database, provisioner, CLOCK);
        assertInstanceOf(WalletResult.Applied.class, await(service.sink(TransactionId.of("s1"), A, Money.ofMinor(200), PAY)));

        for (int i = 0; i < 3; i++) {
            Provisioned.Existing existing = assertInstanceOf(Provisioned.Existing.class, ensure(provisioner, A));
            assertEquals(Money.ofMinor(300), existing.wallet().balance());
        }
        assertEquals(Money.ofMinor(300), balance(A));
        assertEquals(1, grants());
    }

    @Test
    void aRestartDoesNotPayAgain() throws Exception {
        ensure(provisioner(GRANT), A);

        db = db.restart();

        assertInstanceOf(Provisioned.Existing.class, ensure(provisioner(GRANT), A));
        assertEquals(Money.ofMinor(GRANT), balance(A));
        assertEquals(1, grants());
    }

    // --- the caller's transaction ---

    @Test
    void rollingBackTheCallersTransactionRemovesTheWalletAndGrant() throws Exception {
        WalletProvisioner provisioner = provisioner(GRANT);

        // No assertions on the database thread: a failed one is an Error and would fail the manager.
        CompletableFuture<Object> rolledBack = db.database.inTransaction(connection -> {
            if (provisioner.ensureWallet(connection, A, NOW) instanceof Provisioned.Created) {
                throw new IllegalStateException("the caller fails after provisioning (test)");
            }
            return null;
        });

        assertEquals("the caller fails after provisioning (test)", rootFailure(rolledBack).getMessage());
        assertEquals(Optional.empty(), wallet(A));
        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void twoCallsInOneTransactionCreateOneWalletAndOneGrant() throws Exception {
        WalletProvisioner provisioner = provisioner(GRANT);

        List<Provisioned> results = db.inTransaction(connection ->
                List.of(provisioner.ensureWallet(connection, A, NOW), provisioner.ensureWallet(connection, A, NOW)));

        assertInstanceOf(Provisioned.Created.class, results.get(0));
        assertEquals(Money.ofMinor(GRANT), assertInstanceOf(Provisioned.Existing.class, results.get(1)).wallet().balance());
        assertEquals(1, count("SELECT count(*) FROM wallets"));
        assertEquals(1, grants());
    }

    // --- with the wallet service ---

    @Test
    void theWalletServiceKeepsItsIdempotencyWithTheRealProvisioner() throws Exception {
        db.login(provisioner(GRANT), A, B);
        WalletService service = new WalletService(db.database, provisioner(GRANT), CLOCK);
        TransactionId id = TransactionId.of("t1");

        assertInstanceOf(WalletResult.Applied.class, await(service.transfer(id, A, B, Money.ofMinor(100), PAY)));
        assertInstanceOf(WalletResult.AlreadyApplied.class, await(service.transfer(id, A, B, Money.ofMinor(100), PAY)));
        WalletResult.Rejected conflict = assertInstanceOf(WalletResult.Rejected.class,
                await(service.transfer(id, A, B, Money.ofMinor(101), PAY)));

        assertEquals(RejectReason.TRANSACTION_ID_CONFLICT, conflict.reason());
        assertEquals(Money.ofMinor(GRANT - 100), balance(A));
        assertEquals(Money.ofMinor(GRANT + 100), balance(B));
        assertEquals(2, grants());
        assertEquals(3, count("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void aFirstTransferCanSpendTheGrantPaidAtLogin() throws Exception {
        db.login(provisioner(GRANT), A, B);
        WalletService service = new WalletService(db.database, provisioner(GRANT), CLOCK);

        LedgerEntry transfer = assertInstanceOf(WalletResult.Applied.class,
                await(service.transfer(TransactionId.of("t1"), A, B, Money.ofMinor(GRANT), PAY))).entry();

        assertEquals(OptionalLong.of(0), transfer.fromBalanceAfter());
        assertEquals(OptionalLong.of(2 * GRANT), transfer.toBalanceAfter());
        assertEquals(List.of("sys:wallet-init:" + A, "sys:wallet-init:" + B, "t1"),
                db.queryStrings("SELECT transaction_id FROM ledger_entries ORDER BY entry_id"));
    }

    @Test
    void aTransferBeforeAnyLoginCreatesNoWalletsAndNoGrants() throws Exception {
        WalletService service = new WalletService(db.database, provisioner(GRANT), CLOCK);

        WalletResult.Rejected noWallet = assertInstanceOf(WalletResult.Rejected.class,
                await(service.transfer(TransactionId.of("t1"), A, B, Money.ofMinor(1), PAY)));
        WalletResult.Rejected unknown = assertInstanceOf(WalletResult.Rejected.class,
                await(service.transfer(TransactionId.of("t2"), GHOST, A, Money.ofMinor(1), PAY)));

        assertEquals(RejectReason.NO_WALLET, noWallet.reason());
        assertEquals(RejectReason.UNKNOWN_PLAYER, unknown.reason());
        assertEquals(0, count("SELECT count(*) FROM wallets"));
        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));
    }

    // --- finding a wallet ---

    @Test
    void findingAWalletChangesNothing() throws Exception {
        WalletProvisioner provisioner = provisioner(GRANT);

        assertInstanceOf(WalletProvisioning.Lookup.NoWallet.class, find(provisioner, A));
        assertInstanceOf(WalletProvisioning.Lookup.UnknownPlayer.class, find(provisioner, GHOST));
        assertEquals(0, count("SELECT count(*) FROM wallets"));
        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));

        ensure(provisioner, A);

        WalletProvisioning.Lookup.Found found = assertInstanceOf(WalletProvisioning.Lookup.Found.class, find(provisioner, A));
        assertEquals(Money.ofMinor(GRANT), found.wallet().balance());
        assertEquals(1, grants());
    }

    @Test
    void settingsAreRequired() {
        assertThrows(NullPointerException.class, () -> new WalletProvisioner(null));
    }

    // --- helpers ---

    private static WalletProvisioner provisioner(long startingBalanceMinor) {
        return new WalletProvisioner(new EconomySettings(startingBalanceMinor));
    }

    private Provisioned ensure(WalletProvisioning provisioner, UUID owner) throws Exception {
        return await(start(provisioner, owner));
    }

    private WalletProvisioning.Lookup find(WalletProvisioning provisioner, UUID owner) throws Exception {
        return db.submit(connection -> provisioner.findWallet(connection, owner));
    }

    private CompletableFuture<Provisioned> start(WalletProvisioning provisioner, UUID owner) {
        return db.database.inTransaction(connection -> provisioner.ensureWallet(connection, owner, NOW));
    }

    private Optional<Wallet> wallet(UUID owner) throws Exception {
        return db.submit(connection -> new SqliteWalletRepository().find(connection, owner));
    }

    private Money balance(UUID owner) throws Exception {
        return wallet(owner).orElseThrow().balance();
    }

    private long grants() throws Exception {
        return count("SELECT count(*) FROM ledger_entries WHERE reason = 'wallet.initial'"
                + " AND transaction_id = 'sys:wallet-init:' || to_uuid AND type = 'MINT'");
    }

    private long count(String sql) throws Exception {
        return Long.parseLong(db.queryStrings(sql).getFirst());
    }

    private static class DelegatingLedger implements LedgerRepository {
        private final SqliteLedgerRepository real = new SqliteLedgerRepository();

        @Override
        public Optional<LedgerEntry> findByTransactionId(Connection connection, TransactionId id) throws SQLException {
            return real.findByTransactionId(connection, id);
        }

        @Override
        public LedgerEntry insert(Connection connection, NewLedgerEntry entry) throws SQLException {
            return real.insert(connection, entry);
        }

        @Override
        public List<LedgerEntry> history(Connection connection, UUID owner, long beforeEntryId, int limit) throws SQLException {
            return real.history(connection, owner, beforeEntryId, limit);
        }
    }

    private static class DelegatingWallets implements WalletRepository {
        private final SqliteWalletRepository real = new SqliteWalletRepository();

        @Override
        public boolean insertIfAbsent(Connection connection, UUID owner, long now) throws SQLException {
            return real.insertIfAbsent(connection, owner, now);
        }

        @Override
        public Optional<Wallet> find(Connection connection, UUID owner) throws SQLException {
            return real.find(connection, owner);
        }

        @Override
        public boolean debit(Connection connection, UUID owner, Money amount, long now) throws SQLException {
            return real.debit(connection, owner, amount, now);
        }

        @Override
        public boolean credit(Connection connection, UUID owner, Money amount, long now) throws SQLException {
            return real.credit(connection, owner, amount, now);
        }
    }
}
