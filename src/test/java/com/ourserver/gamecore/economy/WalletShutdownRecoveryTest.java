package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.identity.PlayerAccountService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static com.ourserver.gamecore.economy.EconomyTestDatabase.LOGGER;
import static com.ourserver.gamecore.economy.EconomyTestDatabase.WAIT_SECONDS;
import static com.ourserver.gamecore.economy.EconomyTestDatabase.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R7 (GC-201): a shutdown that force-closes the database while a money transaction is open. The real
 * service writes through a ledger repository that stops after the last write, before COMMIT, until
 * the test has closed the manager and reopened the file. The transaction must be gone, and repeating
 * the request with the same ID must apply it once.
 *
 * <p>Limits: the JVM stays alive, so this tests the manager's forced close, where closing the
 * connection ends the open transaction. It does not kill the process or cut power, so SQLite's own
 * crash recovery from a {@code -wal} file is not exercised. Work stopped inside a JDBC call, which
 * can still commit after the close timed out, is DatabaseCloseTest's subject.
 */
@Timeout(60)
class WalletShutdownRecoveryTest {

    private static final UUID A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID NEW_PLAYER = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-01T12:00:00Z"), ZoneOffset.UTC);
    private static final Duration FORCE_CLOSE_AFTER = Duration.ofMillis(200);
    private static final Reason PAY = Reason.of("test.pay");
    private static final long GRANT = 10_000;
    private static final TransactionId TRANSFER = TransactionId.of("r7-transfer");
    private static final TransactionId QUEUED = TransactionId.of("r7-queued");
    private static final Money TWO_COINS = Money.ofMinor(200);

    private enum OnInterrupt {
        /** Keeps waiting, like work that is slow to react: the forced close happens underneath it. */
        IGNORE,
        /** Throws, so the transaction's own rollback races the forced close. */
        THROW
    }

    @TempDir
    Path tempDir;

    private final CountDownLatch paused = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private EconomyTestDatabase db;
    private EconomyTestDatabase restarted;

    @BeforeEach
    void open() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        db.addPlayer(A);
        db.addPlayer(B);
    }

    @AfterEach
    void close() {
        release.countDown();
        db.close();
        if (restarted != null) {
            restarted.close();
        }
    }

    @Test
    void aTransferBeforeCommitIsGoneAfterAForcedCloseWhenItsWorkIgnoresTheInterrupt() throws Exception {
        assertTransferSurvivesNothingAndRetriesOnce(OnInterrupt.IGNORE);
    }

    @Test
    void aTransferBeforeCommitIsGoneAfterAForcedCloseWhenItsWorkReactsToTheInterrupt() throws Exception {
        assertTransferSurvivesNothingAndRetriesOnce(OnInterrupt.THROW);
    }

    private void assertTransferSurvivesNothingAndRetriesOnce(OnInterrupt onInterrupt) throws Exception {
        EconomyServices economy = services(db, 0);
        db.login(new WalletProvisioner(new EconomySettings(0)), A, B);
        assertInstanceOf(WalletResult.Applied.class, await(economy.wallets().mint(TransactionId.of("setup-a"), A, Money.ofMinor(1_000), PAY)));
        assertInstanceOf(WalletResult.Applied.class, await(economy.wallets().mint(TransactionId.of("setup-b"), B, Money.ofMinor(500), PAY)));
        WalletService pausing = new WalletService(db.database, new WalletProvisioner(new EconomySettings(0)),
                new SqliteWalletRepository(), pausingAfterInsertOf(TRANSFER, onInterrupt), CLOCK);

        CompletableFuture<WalletResult> transfer = pausing.transfer(TRANSFER, A, B, TWO_COINS, PAY);
        assertTrue(paused.await(WAIT_SECONDS, TimeUnit.SECONDS), "the transfer never reached its pause");
        CompletableFuture<WalletResult> queued = economy.wallets().mint(QUEUED, A, Money.ofMinor(1), PAY);

        // Both balances and the entry are written by now, but only inside the transaction.
        assertEquals(0, countInFile("SELECT count(*) FROM ledger_entries WHERE transaction_id = '" + TRANSFER + "'"));
        assertEquals(1, countInFile("SELECT count(*) FROM wallets WHERE balance_minor = 1000"));

        assertTrue(db.database.close(FORCE_CLOSE_AFTER), "the forced close must finish: no JDBC call is running");
        assertInstanceOf(IllegalStateException.class, EconomyTestDatabase.rootFailure(queued), "queued work never runs");

        restarted = EconomyTestDatabase.open(tempDir);
        EconomyServices again = services(restarted, 0);
        assertNothingOfTheTransfer(again);

        // The old work now tries to finish on its closed connection. It cannot reach the file.
        release.countDown();
        assertThrows(ExecutionException.class, () -> transfer.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertNothingOfTheTransfer(again);
        assertEquals(Optional.empty(), await(again.wallets().findTransaction(QUEUED)));

        // The same ID applies once; the entry it writes is the only one.
        assertInstanceOf(WalletResult.Applied.class, await(again.wallets().transfer(TRANSFER, A, B, TWO_COINS, PAY)));
        assertInstanceOf(WalletResult.AlreadyApplied.class, await(again.wallets().transfer(TRANSFER, A, B, TWO_COINS, PAY)));

        assertEquals(Money.ofMinor(800), balance(again, A));
        assertEquals(Money.ofMinor(700), balance(again, B));
        assertEquals(1, count("SELECT count(*) FROM ledger_entries WHERE transaction_id = '" + TRANSFER + "'"));
        assertEquals(3, count("SELECT count(*) FROM ledger_entries"));
        assertAuditPasses(3);
    }

    private void assertNothingOfTheTransfer(EconomyServices economy) throws Exception {
        assertEquals(Optional.empty(), await(economy.wallets().findTransaction(TRANSFER)));
        assertEquals(Money.ofMinor(1_000), balance(economy, A));
        assertEquals(Money.ofMinor(500), balance(economy, B));
        assertEquals(2, count("SELECT count(*) FROM ledger_entries"));
        assertAuditPasses(2);
    }

    @Test
    void aFirstLoginBeforeCommitLeavesNoAccountWalletOrGrantAfterAForcedClose() throws Exception {
        TransactionId grant = TransactionId.walletInit(NEW_PLAYER);
        WalletProvisioner provisioner = new WalletProvisioner(new EconomySettings(GRANT), new SqliteWalletRepository(),
                pausingAfterInsertOf(grant, OnInterrupt.IGNORE));
        PlayerAccountService pausing = new PlayerAccountService(db.database, CLOCK,
                List.of(new WalletLoginParticipant(provisioner)));

        CompletableFuture<PlayerAccountService.LoginRecord> login = pausing.recordLogin(NEW_PLAYER, "Steve");
        assertTrue(paused.await(WAIT_SECONDS, TimeUnit.SECONDS), "the login never reached its pause");

        assertTrue(db.database.close(FORCE_CLOSE_AFTER), "the forced close must finish: no JDBC call is running");

        restarted = EconomyTestDatabase.open(tempDir);
        assertNothingOfTheLogin();
        release.countDown();
        assertThrows(ExecutionException.class, () -> login.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertNothingOfTheLogin();

        PlayerAccountService accounts = new PlayerAccountService(restarted.database, CLOCK,
                List.of(services(restarted, GRANT).loginParticipant()));
        assertTrue(await(accounts.recordLogin(NEW_PLAYER, "Steve")).newAccount(), "nothing of the first try survived");
        assertFalse(await(accounts.recordLogin(NEW_PLAYER, "Steve")).newAccount());

        assertEquals(Money.ofMinor(GRANT), balance(services(restarted, GRANT), NEW_PLAYER));
        assertEquals(1, count("SELECT count(*) FROM ledger_entries WHERE transaction_id = '" + grant + "'"));
        assertEquals(1, count("SELECT count(*) FROM ledger_entries"));
        assertAuditPasses(1);
    }

    private void assertNothingOfTheLogin() throws Exception {
        assertEquals(0, count("SELECT count(*) FROM players WHERE player_uuid = '" + NEW_PLAYER + "'"));
        assertEquals(0, count("SELECT count(*) FROM wallets"));
        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));
        assertAuditPasses(0);
    }

    // --- helpers ---

    private static EconomyServices services(EconomyTestDatabase database, long startingBalanceMinor) {
        return EconomyServices.create(database.database, new EconomySettings(startingBalanceMinor), CLOCK, LOGGER);
    }

    // Writes as usual, but after writing the target entry stops until the test releases it. The entry
    // is the last write of its transaction, so what follows it is COMMIT.
    private LedgerRepository pausingAfterInsertOf(TransactionId target, OnInterrupt onInterrupt) {
        LedgerRepository real = new SqliteLedgerRepository();
        return new LedgerRepository() {
            @Override
            public Optional<LedgerEntry> findByTransactionId(Connection connection, TransactionId id) throws SQLException {
                return real.findByTransactionId(connection, id);
            }

            @Override
            public LedgerEntry insert(Connection connection, NewLedgerEntry entry) throws SQLException {
                LedgerEntry written = real.insert(connection, entry);
                if (entry.transactionId().equals(target)) {
                    paused.countDown();
                    awaitRelease(onInterrupt);
                }
                return written;
            }

            @Override
            public List<LedgerEntry> history(Connection connection, UUID owner, long beforeEntryId, int limit)
                    throws SQLException {
                return real.history(connection, owner, beforeEntryId, limit);
            }
        };
    }

    // Bounded, and never lets the transaction go on to COMMIT unless the test released it.
    private void awaitRelease(OnInterrupt onInterrupt) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(50);
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    if (release.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                        return;
                    }
                    throw new IllegalStateException("the test never released this work");
                } catch (InterruptedException e) {
                    interrupted = true;
                    if (onInterrupt == OnInterrupt.THROW) {
                        throw new IllegalStateException("interrupted before COMMIT (test)", e);
                    }
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static Money balance(EconomyServices economy, UUID owner) throws Exception {
        return await(economy.wallets().wallet(owner)).orElseThrow().balance();
    }

    private int count(String sql) throws Exception {
        return Integer.parseInt(restarted.queryStrings(sql).getFirst());
    }

    // Through a connection of its own: what the file holds for anyone outside the transaction.
    private int countInFile(String sql) throws SQLException {
        try (Connection direct = DriverManager.getConnection("jdbc:sqlite:" + EconomyTestDatabase.file(tempDir));
             PreparedStatement statement = direct.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getInt(1);
        }
    }

    private void assertAuditPasses(long entries) throws Exception {
        AuditReport report = await(new LedgerAudit(restarted.database).run());
        assertEquals(AuditReport.Result.PASS, report.result(), report.toString());
        assertEquals(entries, report.entryCount());
        assertEquals(List.of("ok"), restarted.queryStrings("PRAGMA integrity_check"));
        assertEquals(List.of(), restarted.queryStrings("PRAGMA foreign_key_check"));
        assertFalse(restarted.database.isFailed());
    }
}
