package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.ourserver.gamecore.economy.EconomyTestDatabase.await;
import static com.ourserver.gamecore.economy.WalletServiceTest.coins;
import static com.ourserver.gamecore.economy.WalletServiceTest.id;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link WalletService} under failures, concurrency, lock contention and restart, on real SQLite. */
class WalletServiceFailureTest {

    private static final UUID A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final Reason PAY = Reason.of("test.pay");

    @TempDir
    Path tempDir;

    private EconomyTestDatabase db;
    private TestWalletProvisioning provisioning;
    private WalletService service;

    @BeforeEach
    void open() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        db.addPlayer(A);
        db.addPlayer(B);
        provisioning = new TestWalletProvisioning(coins(1));
        db.login(provisioning, A, B);
        service = new WalletService(db.database, provisioning, Clock.systemUTC());
    }

    @AfterEach
    void close() throws Exception {
        assertEquals(0, db.walletsOutOfBalance(), "wallets out of balance with the ledger");
        assertEquals(0, db.supplyDifference(), "money supply differs from the ledger");
        assertFalse(db.database.isFailed());
        db.close();
    }

    @Test
    void fiftyConcurrentRequestsWithOneIdApplyOnce() throws Exception {
        List<WalletResult> results = concurrently(50, i -> service.mint(id("same"), A, coins(10), PAY));

        assertEquals(1, results.stream().filter(r -> r instanceof WalletResult.Applied).count());
        assertEquals(49, results.stream().filter(r -> r instanceof WalletResult.AlreadyApplied).count());
        assertEquals(Money.ofMinor(1100), balance(A)); // initial grant 1 coin + 10 coins, once
        assertEquals(List.of("3"), db.queryStrings("SELECT count(*) FROM ledger_entries")); // two grants, one mint
    }

    @Test
    void concurrentTransfersLoseNoUpdate() throws Exception {
        await(service.mint(id("seed"), A, coins(100), PAY));

        List<WalletResult> results = concurrently(100, i -> service.transfer(id("t" + i), A, B, Money.ofMinor(10), PAY));

        assertTrue(results.stream().allMatch(r -> r instanceof WalletResult.Applied));
        assertEquals(Money.ofMinor(100 + 10_000 - 1000), balance(A));
        assertEquals(Money.ofMinor(100 + 1000), balance(B));
    }

    @Test
    void aFailedLedgerInsertRollsBackEveryBalance() throws Exception {
        LedgerRepository failingInsert = new DelegatingLedger() {
            @Override
            public LedgerEntry insert(Connection connection, NewLedgerEntry entry) throws SQLException {
                throw new SQLException("ledger insert fails (test)");
            }
        };
        service = new WalletService(db.database, provisioning, new SqliteWalletRepository(), failingInsert, Clock.systemUTC());

        Throwable failure = EconomyTestDatabase.rootFailure(service.transfer(id("t1"), A, B, coins(1), PAY));

        assertEquals("ledger insert fails (test)", failure.getMessage());
        assertEquals(Money.ofMinor(100), balance(A));
        assertEquals(Money.ofMinor(100), balance(B));
        assertEquals(List.of("2"), db.queryStrings("SELECT count(*) FROM ledger_entries")); // the two grants
    }

    @Test
    void aReceiverUpdateThatChangesNothingRollsBackThePayer() throws Exception {
        WalletService real = new WalletService(db.database, provisioning, Clock.systemUTC());
        await(real.mint(id("seed"), A, coins(5), PAY));
        WalletRepository creditFails = new DelegatingWallets() {
            @Override
            public boolean credit(Connection connection, UUID owner, Money amount, long now) throws SQLException {
                return owner.equals(B) ? false : super.credit(connection, owner, amount, now);
            }
        };
        service = new WalletService(db.database, provisioning, creditFails, new SqliteLedgerRepository(), Clock.systemUTC());

        Throwable failure = EconomyTestDatabase.rootFailure(service.transfer(id("t1"), A, B, coins(2), PAY));

        // An update that should have worked but did not is a fault, not a refusal: the future fails.
        assertInstanceOf(IllegalStateException.class, failure);
        assertEquals(Money.ofMinor(600), balance(A));
        assertEquals(Money.ofMinor(100), balance(B));
        assertEquals(Optional.empty(), await(real.findTransaction(id("t1"))));
    }

    @Test
    void aProvisioningFailureAtLoginRollsBackTheWalletAndTheGrantAndTheNextLoginPaysOnce() throws Exception {
        UUID newPlayer = UUID.fromString("33333333-3333-4333-8333-333333333333");
        db.addPlayer(newPlayer);
        provisioning.failAfterGrant.set(true);

        Throwable failure = EconomyTestDatabase.rootFailure(
                db.database.inTransaction(connection -> provisioning.ensureWallet(connection, newPlayer, 1)));

        assertInstanceOf(SQLException.class, failure);
        assertEquals("provisioning fails after the grant (test)", failure.getMessage());
        assertEquals(Optional.empty(), await(service.wallet(newPlayer)));
        assertEquals(List.of("2"), db.queryStrings("SELECT count(*) FROM ledger_entries")); // A's and B's grants

        provisioning.failAfterGrant.set(false);
        db.login(provisioning, newPlayer, newPlayer);
        assertEquals(Money.ofMinor(100), balance(newPlayer));
        assertEquals(List.of("3"), db.queryStrings("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void aFailedWalletLookupFailsTheFutureAndIsNotReportedAsARefusal() throws Exception {
        TestWalletProvisioning failingLookup = new TestWalletProvisioning(coins(1)) {
            @Override
            public Lookup findWallet(Connection connection, UUID owner) throws SQLException {
                throw new SQLException("wallet lookup fails (test)");
            }
        };
        service = new WalletService(db.database, failingLookup, Clock.systemUTC());

        Throwable failure = EconomyTestDatabase.rootFailure(service.mint(id("m1"), A, coins(1), PAY));

        assertEquals("wallet lookup fails (test)", failure.getMessage());
        assertEquals(Money.ofMinor(100), balance(A));
        assertEquals(Optional.empty(), await(service.findTransaction(id("m1"))));
    }

    @Test
    void aBusyDatabaseFailsTheRequestAndTheSameIdSucceedsAfterwards() throws Exception {
        try (Connection other = DriverManager.getConnection("jdbc:sqlite:" + EconomyTestDatabase.file(tempDir));
             Statement statement = other.createStatement()) {
            statement.execute("PRAGMA busy_timeout = 0");
            statement.execute("BEGIN IMMEDIATE"); // another process holds the write lock

            Throwable failure = EconomyTestDatabase.rootFailure(service.mint(id("m1"), A, coins(1), PAY));
            assertTrue(String.valueOf(failure.getMessage()).contains("SQLITE_BUSY"), failure.getMessage());

            statement.execute("ROLLBACK");
        }
        assertFalse(db.database.isFailed());
        assertEquals(Optional.empty(), await(service.findTransaction(id("m1"))));

        assertInstanceOf(WalletResult.Applied.class, await(service.mint(id("m1"), A, coins(1), PAY)));
        assertInstanceOf(WalletResult.AlreadyApplied.class, await(service.mint(id("m1"), A, coins(1), PAY)));
        assertEquals(Money.ofMinor(200), balance(A));
    }

    @Test
    void balancesAndTheLedgerSurviveARestart() throws Exception {
        await(service.mint(id("m1"), A, coins(10), PAY));
        await(service.transfer(id("t1"), A, B, coins(3), PAY));
        List<LedgerEntry> historyBefore = await(service.history(A, Long.MAX_VALUE, 100));

        db = db.restart();
        service = new WalletService(db.database, provisioning, Clock.systemUTC());

        assertEquals(Money.ofMinor(800), balance(A));
        assertEquals(Money.ofMinor(400), balance(B));
        assertEquals(historyBefore, await(service.history(A, Long.MAX_VALUE, 100)));
        assertInstanceOf(WalletResult.AlreadyApplied.class, await(service.transfer(id("t1"), A, B, coins(3), PAY)));
        assertEquals(Money.ofMinor(800), balance(A));
    }

    // --- helpers ---

    private interface Request {
        CompletableFuture<WalletResult> start(int index);
    }

    // Starts the requests from many threads at once, then waits for all of them.
    private static List<WalletResult> concurrently(int count, Request request) throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(16);
        try {
            List<Future<CompletableFuture<WalletResult>>> started = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                int index = i;
                started.add(threads.submit(() -> request.start(index)));
            }
            List<WalletResult> results = new ArrayList<>();
            for (Future<CompletableFuture<WalletResult>> future : started) {
                results.add(await(future.get()));
            }
            return results;
        } finally {
            threads.shutdownNow();
        }
    }

    private Money balance(UUID owner) throws Exception {
        return await(service.wallet(owner)).orElseThrow().balance();
    }

    private static class DelegatingLedger implements LedgerRepository {
        private final SqliteLedgerRepository real = new SqliteLedgerRepository();

        @Override
        public Optional<LedgerEntry> findByTransactionId(Connection connection, TransactionId transactionId) throws SQLException {
            return real.findByTransactionId(connection, transactionId);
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
