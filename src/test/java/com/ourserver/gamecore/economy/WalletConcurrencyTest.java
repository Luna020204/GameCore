package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.economy.WalletProvisioning.Provisioned;
import com.ourserver.gamecore.identity.PlayerAccount;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

import static com.ourserver.gamecore.economy.EconomyTestDatabase.LOGGER;
import static com.ourserver.gamecore.economy.EconomyTestDatabase.WAIT_SECONDS;
import static com.ourserver.gamecore.economy.EconomyTestDatabase.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R5: wallets requested from many threads at once. Each request thread waits at a shared gate,
 * then submits its own work through the database manager; the manager runs the work one piece at
 * a time on its database thread. What is checked is that the results of that serialized work are
 * right, whatever order the requests arrive in.
 *
 * <p>This exercises the economy's own entry points. Concurrent logins through the whole login path
 * are in GameCoreEconomyLoginTest.
 */
class WalletConcurrencyTest {

    private static final UUID A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final long NOW = Instant.parse("2026-11-01T12:00:00Z").toEpochMilli();
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC);
    private static final long GRANT = 10_000;
    private static final int REQUESTS = 20;
    private static final Reason PAY = Reason.of("test.pay");

    @TempDir
    Path tempDir;

    private EconomyTestDatabase db;

    @BeforeEach
    void open() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        db.addPlayer(A);
    }

    @AfterEach
    void close() throws Exception {
        try {
            AuditReport report = await(new LedgerAudit(db.database).run());
            assertEquals(AuditReport.Result.PASS, report.result(), report.toString());
            assertEquals(List.of(), report.walletMismatches());
            assertEquals(List.of(), report.balanceAfterMismatches());
            assertEquals(0, report.unverifiableWalletCount());
            assertEquals(report.supply().walletTotalMinor(), report.supply().ledgerSupplyMinor());
            assertEquals(0, count("SELECT count(*) - count(DISTINCT transaction_id) FROM ledger_entries"));
            assertFalse(db.database.isFailed());
        } finally {
            db.close();
        }
    }

    @Test
    void twentyFirstRequestsForOnePlayerCreateOneWalletAndPayOnce() throws Exception {
        WalletProvisioner provisioner = new WalletProvisioner(new EconomySettings(GRANT));

        List<Provisioned> results = concurrently(REQUESTS, i -> ensure(provisioner, A));

        assertOneCreatedRestExisting(results, true);
        assertEquals(1, count("SELECT count(*) FROM wallets WHERE player_uuid = '" + A + "'"));
        assertEquals(List.of("sys:wallet-init:" + A), grantIds());
        assertEquals(Money.ofMinor(GRANT), balance(A));
        assertEquals(OptionalLong.of(GRANT), audit().supply().walletTotalMinor());
        assertEquals(OptionalLong.of(GRANT), audit().supply().ledgerSupplyMinor());
        assertEquals(1, count("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void twentyFirstRequestsWithAZeroStartingBalanceCreateOneEmptyWallet() throws Exception {
        WalletProvisioner provisioner = new WalletProvisioner(new EconomySettings(0));

        List<Provisioned> results = concurrently(REQUESTS, i -> ensure(provisioner, A));

        assertOneCreatedRestExisting(results, false);
        assertEquals(1, count("SELECT count(*) FROM wallets"));
        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));
        assertEquals(Money.ZERO, balance(A));
    }

    @Test
    void twentyRequestsForAnExistingWalletChangeNothing() throws Exception {
        WalletProvisioner provisioner = new WalletProvisioner(new EconomySettings(GRANT));
        await(ensure(provisioner, A));

        List<Provisioned> results = concurrently(REQUESTS, i -> ensure(provisioner, A));

        for (Provisioned result : results) {
            assertEquals(Money.ofMinor(GRANT), assertInstanceOf(Provisioned.Existing.class, result).wallet().balance());
        }
        assertEquals(List.of("sys:wallet-init:" + A), grantIds());
        assertEquals(Money.ofMinor(GRANT), balance(A));
    }

    @Test
    void manyPlayersAtOnceEachGetOneWalletAndOneGrant() throws Exception {
        List<UUID> players = new ArrayList<>();
        for (int i = 0; i < REQUESTS; i++) {
            UUID player = new UUID(0x5555555555554555L, 0x8000000000000000L | i);
            db.addPlayer(player);
            players.add(player);
        }
        WalletProvisioner provisioner = new WalletProvisioner(new EconomySettings(GRANT));

        // Two requests per player, all released together.
        List<Provisioned> results = concurrently(2 * REQUESTS, i -> ensure(provisioner, players.get(i % REQUESTS)));

        assertEquals(REQUESTS, results.stream().filter(Provisioned.Created.class::isInstance).count());
        assertEquals(REQUESTS, results.stream().filter(Provisioned.Existing.class::isInstance).count());
        for (UUID player : players) {
            assertEquals(Money.ofMinor(GRANT), balance(player));
            assertEquals(1, count("SELECT count(*) FROM ledger_entries WHERE transaction_id = 'sys:wallet-init:"
                    + player + "'"));
        }
        // A's account exists too but nobody asked for its wallet.
        assertEquals(REQUESTS, count("SELECT count(*) FROM wallets"));
        assertEquals(new AuditReport.InitialGrants(REQUESTS, OptionalLong.of(REQUESTS * GRANT)), audit().initialGrants());
    }

    @Test
    void loginsAndWalletServiceRequestsAtOnceShareOneGrant() throws Exception {
        EconomyServices economy = EconomyServices.create(db.database, new EconomySettings(GRANT), CLOCK, LOGGER);
        PlayerAccount account = new PlayerAccount(A, "alice", 1, NOW);

        // Half of the requests come in as logins, half as mints through the wallet service. A mint
        // that the database reaches before the first login finds no wallet; any other is applied.
        List<Object> results = concurrently(REQUESTS, i -> i % 2 == 0
                ? db.database.<Object>inTransaction(connection -> {
                    economy.loginParticipant().onLogin(connection, account, false);
                    return "login";
                })
                : economy.wallets().mint(TransactionId.of("m" + i), A, Money.ofMinor(1), PAY));

        long applied = 0;
        for (Object result : results) {
            if (result instanceof WalletResult.Rejected rejected) {
                assertEquals(RejectReason.NO_WALLET, rejected.reason());
            } else if (!"login".equals(result)) {
                assertInstanceOf(WalletResult.Applied.class, result);
                applied++;
            }
        }
        assertEquals(List.of("sys:wallet-init:" + A), grantIds());
        assertEquals(Money.ofMinor(GRANT + applied), balance(A));
        assertEquals(Map.of("MINT", 1L + applied), audit().countsByType());
    }

    @Test
    void aTransactionThatReachesTheDatabaseBeforeTheLoginIsRefusedAndOneAfterItIsApplied() throws Exception {
        EconomyServices economy = EconomyServices.create(db.database, new EconomySettings(GRANT), CLOCK, LOGGER);
        PlayerAccount account = new PlayerAccount(A, "alice", 1, NOW);
        // One database thread, first in, first out: the order of these three calls is the order they run in.
        CompletableFuture<WalletResult> before = economy.wallets().mint(TransactionId.of("m1"), A, Money.ofMinor(1), PAY);
        CompletableFuture<Object> login = db.database.inTransaction(connection -> {
            economy.loginParticipant().onLogin(connection, account, false);
            return null;
        });
        CompletableFuture<WalletResult> after = economy.wallets().mint(TransactionId.of("m1"), A, Money.ofMinor(1), PAY);

        assertEquals(RejectReason.NO_WALLET, assertInstanceOf(WalletResult.Rejected.class, await(before)).reason());
        await(login);
        assertInstanceOf(WalletResult.Applied.class, await(after));

        assertEquals(List.of("sys:wallet-init:" + A), grantIds());
        assertEquals(Money.ofMinor(GRANT + 1), balance(A));
    }

    @Test
    void transfersRacingTheFirstLoginOfTheirReceiverNeverPayItTwice() throws Exception {
        UUID receiver = UUID.fromString("66666666-6666-4666-8666-666666666666");
        db.addPlayer(receiver);
        EconomyServices economy = EconomyServices.create(db.database, new EconomySettings(GRANT), CLOCK, LOGGER);
        PlayerAccount account = new PlayerAccount(receiver, "bob", 1, NOW);
        await(db.database.inTransaction(connection -> {
            economy.loginParticipant().onLogin(connection, new PlayerAccount(A, "alice", 1, NOW), false);
            return null;
        }));

        List<Object> results = concurrently(REQUESTS, i -> i % 2 == 0
                ? db.database.<Object>inTransaction(connection -> {
                    economy.loginParticipant().onLogin(connection, account, false);
                    return "login";
                })
                : economy.wallets().transfer(TransactionId.of("t" + i), A, receiver, Money.ofMinor(1), PAY));

        long applied = results.stream().filter(WalletResult.Applied.class::isInstance).count();
        long refused = results.stream().filter(WalletResult.Rejected.class::isInstance).count();
        assertEquals(REQUESTS / 2, applied + refused);
        assertEquals(1, count("SELECT count(*) FROM ledger_entries WHERE transaction_id = 'sys:wallet-init:" + receiver + "'"));
        assertEquals(Money.ofMinor(GRANT - applied), balance(A));
        assertEquals(Money.ofMinor(GRANT + applied), balance(receiver));
    }

    // --- helpers ---

    /**
     * Starts {@code count} request threads, holds them at a gate until all are waiting, then lets
     * them submit their work at once. Every result is awaited with a time limit; a failed request
     * fails the test.
     */
    private <T> List<T> concurrently(int count, Function<Integer, CompletableFuture<? extends T>> request)
            throws Exception {
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch go = new CountDownLatch(1);
        // One thread per request, so every request can wait at the gate at the same time. The
        // threads only submit; the database thread does the work, so nothing here waits on itself.
        try (ExecutorService threads = Executors.newFixedThreadPool(count)) {
            List<Future<CompletableFuture<? extends T>>> submitted = new ArrayList<>();
            try {
                for (int i = 0; i < count; i++) {
                    int index = i;
                    Callable<CompletableFuture<? extends T>> task = () -> {
                        ready.countDown();
                        if (!go.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                            throw new TimeoutException("request " + index + " was never released");
                        }
                        return request.apply(index);
                    };
                    submitted.add(threads.submit(task));
                }
                assertTrue(ready.await(WAIT_SECONDS, TimeUnit.SECONDS), "not every request thread started");
            } finally {
                go.countDown();
            }
            List<T> results = new ArrayList<>();
            for (Future<CompletableFuture<? extends T>> future : submitted) {
                results.add(future.get(WAIT_SECONDS, TimeUnit.SECONDS).get(WAIT_SECONDS, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    private CompletableFuture<Provisioned> ensure(WalletProvisioning provisioner, UUID owner) {
        return db.database.inTransaction(connection -> provisioner.ensureWallet(connection, owner, NOW));
    }

    private static void assertOneCreatedRestExisting(List<Provisioned> results, boolean withGrant) {
        assertEquals(REQUESTS, results.size());
        List<Provisioned.Created> created = results.stream()
                .filter(Provisioned.Created.class::isInstance).map(Provisioned.Created.class::cast).toList();
        assertEquals(1, created.size(), "exactly one request creates the wallet");
        assertEquals(withGrant, created.getFirst().initialGrant().isPresent());
        assertEquals(REQUESTS - 1, results.stream().filter(Provisioned.Existing.class::isInstance).count());
        for (Provisioned result : results) {
            Wallet wallet = result instanceof Provisioned.Created c ? c.wallet()
                    : assertInstanceOf(Provisioned.Existing.class, result).wallet();
            assertEquals(Money.ofMinor(withGrant ? GRANT : 0), wallet.balance());
        }
    }

    private AuditReport audit() throws Exception {
        return await(new LedgerAudit(db.database).run());
    }

    private List<String> grantIds() throws Exception {
        return db.queryStrings("SELECT transaction_id FROM ledger_entries WHERE reason = 'wallet.initial'"
                + " AND type = 'MINT' ORDER BY entry_id");
    }

    private Money balance(UUID owner) throws Exception {
        return db.submit(connection -> new SqliteWalletRepository().find(connection, owner)).orElseThrow().balance();
    }

    private long count(String sql) throws Exception {
        return Long.parseLong(db.queryStrings(sql).getFirst());
    }
}
