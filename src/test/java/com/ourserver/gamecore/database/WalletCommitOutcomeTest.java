package com.ourserver.gamecore.database;

import com.ourserver.gamecore.economy.AuditReport;
import com.ourserver.gamecore.economy.EconomyServices;
import com.ourserver.gamecore.economy.EconomySettings;
import com.ourserver.gamecore.economy.LedgerAudit;
import com.ourserver.gamecore.economy.LedgerEntry;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.Reason;
import com.ourserver.gamecore.economy.TransactionId;
import com.ourserver.gamecore.economy.WalletResult;
import com.ourserver.gamecore.identity.PlayerAccount;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R8 (GC-201): a wallet transaction whose COMMIT outcome is unknown, then a restart, then the same
 * request again with the same transaction ID. It must end up applied exactly once.
 *
 * <p>Two cases are forced through a connection proxy, in the style of
 * {@link DatabaseCommitRestartTest}:
 * <ul>
 *   <li>A: COMMIT really runs, then an error is reported. The work is in the file.</li>
 *   <li>B, a simulation: instead of COMMIT the proxy runs ROLLBACK, then reports an error. This
 *       stands in for SQLite ending a transaction by rolling it back on its own (for example
 *       after an I/O error); no real disk fault is produced. The work is not in the file.</li>
 * </ul>
 * Either way SQLite holds no transaction afterwards, so the manager cannot tell the cases apart:
 * it reports {@link CommitOutcomeUnknownException} and fails closed.
 *
 * <p>This test lives in the database package only because the manager's connection-wrapping
 * constructor is package-private. It uses the economy's public API; production database code does
 * not depend on the economy.
 */
class WalletCommitOutcomeTest {

    private static final Logger LOGGER = Logger.getLogger(WalletCommitOutcomeTest.class.getName());
    private static final long WAIT_SECONDS = 10;
    private static final UUID A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final long NOW = Instant.parse("2026-11-01T12:00:00Z").toEpochMilli();
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC);
    private static final long GRANT = 500;
    private static final Reason PAY = Reason.of("test.pay");

    private enum Fault {
        /** A: COMMIT runs, then an error is reported. */
        COMMIT_THEN_FAIL,
        /** B (simulated): ROLLBACK runs in place of COMMIT, then an error is reported. */
        ROLLBACK_THEN_FAIL
    }

    @TempDir
    Path tempDir;

    private Path file;
    private final AtomicReference<Fault> armed = new AtomicReference<>();
    private final AtomicInteger commits = new AtomicInteger();
    private final AtomicInteger faultsInjected = new AtomicInteger();
    private DatabaseManager failing;
    private DatabaseManager restarted;

    @AfterEach
    void closeBoth() {
        if (failing != null) {
            failing.close();
        }
        if (restarted != null) {
            restarted.close();
        }
    }

    // --- A: committed, outcome unknown ---

    @Test
    void caseA_mintCommittedButReportedUnknownIsFoundAfterRestartAndNotAppliedAgain() throws Exception {
        EconomyServices economy = openFailing(0, A);
        TransactionId id = TransactionId.of("r8-mint-a");

        unknownOutcome(Fault.COMMIT_THEN_FAIL, () -> economy.wallets().mint(id, A, Money.ofMinor(1_000), PAY));

        // Before the restart, straight from the file: the mint is there.
        assertEquals(1, countInFile("SELECT count(*) FROM ledger_entries WHERE transaction_id = 'r8-mint-a'"));
        EconomyServices again = restart(0);
        LedgerEntry found = await(again.wallets().findTransaction(id)).orElseThrow();
        assertEquals(Money.ofMinor(1_000), found.amount());

        WalletResult.AlreadyApplied retry = assertInstanceOf(WalletResult.AlreadyApplied.class,
                await(again.wallets().mint(id, A, Money.ofMinor(1_000), PAY)));

        assertEquals(found, retry.entry());
        assertEquals(Money.ofMinor(1_000), balance(again, A));
        assertEquals(1, count("SELECT count(*) FROM ledger_entries WHERE transaction_id = 'r8-mint-a'"));
        assertEquals(0, grants());
        assertAuditPasses();
    }

    @Test
    void caseA_firstTransferBetweenLoggedInPlayersCommittedButReportedUnknownIsAppliedOnce() throws Exception {
        EconomyServices economy = openFailing(GRANT, A, B);
        TransactionId id = TransactionId.of("r8-transfer-a");

        // Both got their starting balance at login; this transaction only moves 200 from A to B.
        unknownOutcome(Fault.COMMIT_THEN_FAIL, () -> economy.wallets().transfer(id, A, B, Money.ofMinor(200), PAY));

        assertEquals(3, countInFile("SELECT count(*) FROM ledger_entries"));
        EconomyServices again = restart(GRANT);
        assertTrue(await(again.wallets().findTransaction(id)).isPresent());

        assertInstanceOf(WalletResult.AlreadyApplied.class,
                await(again.wallets().transfer(id, A, B, Money.ofMinor(200), PAY)));

        assertTransferAppliedOnce(again, "r8-transfer-a");
        assertAuditPasses();
    }

    // --- B (simulated): not committed, outcome unknown ---

    @Test
    void caseB_simulated_mintRolledBackButReportedUnknownIsAppliedOnceByTheRetry() throws Exception {
        EconomyServices economy = openFailing(0, A);
        TransactionId id = TransactionId.of("r8-mint-b");

        unknownOutcome(Fault.ROLLBACK_THEN_FAIL, () -> economy.wallets().mint(id, A, Money.ofMinor(1_000), PAY));

        assertEquals(0, countInFile("SELECT count(*) FROM ledger_entries"));
        assertEquals(1, countInFile("SELECT count(*) FROM wallets WHERE balance_minor = 0"));
        EconomyServices again = restart(0);
        assertEquals(Optional.empty(), await(again.wallets().findTransaction(id)));

        assertInstanceOf(WalletResult.Applied.class, await(again.wallets().mint(id, A, Money.ofMinor(1_000), PAY)));
        assertInstanceOf(WalletResult.AlreadyApplied.class,
                await(again.wallets().mint(id, A, Money.ofMinor(1_000), PAY)));

        assertEquals(Money.ofMinor(1_000), balance(again, A));
        assertEquals(1, count("SELECT count(*) FROM ledger_entries WHERE transaction_id = 'r8-mint-b'"));
        assertEquals(0, grants());
        assertAuditPasses();
    }

    @Test
    void caseB_simulated_firstTransferRolledBackButReportedUnknownMovesNothingAndIsAppliedOnceByTheRetry()
            throws Exception {
        EconomyServices economy = openFailing(GRANT, A, B);
        TransactionId id = TransactionId.of("r8-transfer-b");

        unknownOutcome(Fault.ROLLBACK_THEN_FAIL, () -> economy.wallets().transfer(id, A, B, Money.ofMinor(200), PAY));

        // Not the transfer: only the wallets and grants from the two logins, untouched.
        assertEquals(2, countInFile("SELECT count(*) FROM wallets WHERE balance_minor = " + GRANT));
        assertEquals(0, countInFile("SELECT count(*) FROM ledger_entries WHERE transaction_id = 'r8-transfer-b'"));
        assertEquals(2, countInFile("SELECT count(*) FROM ledger_entries"));
        EconomyServices again = restart(GRANT);
        assertEquals(Optional.empty(), await(again.wallets().findTransaction(id)));

        assertInstanceOf(WalletResult.Applied.class, await(again.wallets().transfer(id, A, B, Money.ofMinor(200), PAY)));
        assertInstanceOf(WalletResult.AlreadyApplied.class,
                await(again.wallets().transfer(id, A, B, Money.ofMinor(200), PAY)));

        assertTransferAppliedOnce(again, "r8-transfer-b");
        assertAuditPasses();
    }

    // --- helpers ---

    // A fresh file, migrated and with the players logged in, on a manager whose connection can be
    // told to break its next COMMIT. Nothing is armed yet, so setup commits normally.
    private EconomyServices openFailing(long startingBalanceMinor, UUID... players) throws Exception {
        file = tempDir.resolve("gamecore.db");
        failing = new DatabaseManager(file, LOGGER, this::breakableCommit);
        await(failing.open());
        await(new MigrationRunner(Migrations.all(), CLOCK, LOGGER).migrate(failing));
        EconomyServices economy = EconomyServices.create(failing, new EconomySettings(startingBalanceMinor), CLOCK, LOGGER);
        for (UUID player : players) {
            await(failing.submit(c -> {
                try (PreparedStatement statement = c.prepareStatement("INSERT INTO players VALUES (?, ?, 1, 1)")) {
                    statement.setString(1, player.toString());
                    statement.setString(2, "p" + player.toString().substring(0, 8));
                    return statement.executeUpdate();
                }
            }));
            PlayerAccount account = new PlayerAccount(player, "p" + player.toString().substring(0, 8), 1, 1);
            await(failing.inTransaction(c -> {
                economy.loginParticipant().onLogin(c, account, false);
                return null;
            }));
        }
        assertEquals(0, faultsInjected.get(), "setup must not meet the fault");
        return economy;
    }

    // Arms the fault for exactly the request's COMMIT, then checks what the caller and manager see.
    private void unknownOutcome(Fault fault, Supplier<CompletableFuture<WalletResult>> request) throws Exception {
        int commitsBefore = commits.get();
        armed.set(fault);

        CompletableFuture<WalletResult> result = request.get();

        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> result.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(1, faultsInjected.get(), "the fault was injected once");
        assertEquals(commitsBefore + 1, commits.get(), "into the request's own COMMIT, the only one since arming");
        assertEquals(null, armed.get());
        DatabaseException reported = assertInstanceOf(DatabaseException.class, failure.getCause());
        CommitOutcomeUnknownException unknown = assertInstanceOf(CommitOutcomeUnknownException.class, reported.getCause());
        assertTrue(unknown.getCause().getMessage().contains("simulated"), unknown.getCause().getMessage());

        // The manager failed closed and refuses everything until a restart.
        assertTrue(failing.isFailed());
        Throwable refused = refusal(() -> failing.submit(c -> 1));
        assertInstanceOf(IllegalStateException.class, refused);
        assertTrue(refused.getMessage().contains("FAILED"), refused.getMessage());
        failing.close();
    }

    // Closes nothing more; opens the same file on a plain manager, as a server restart would.
    private EconomyServices restart(long startingBalanceMinor) throws Exception {
        restarted = new DatabaseManager(file, LOGGER);
        await(restarted.open());
        assertEquals(java.util.List.of(), await(new MigrationRunner(Migrations.all(), CLOCK, LOGGER)
                .migrate(restarted)).appliedVersions(), "the restart migrates nothing");
        assertFalse(restarted.isFailed());
        return EconomyServices.create(restarted, new EconomySettings(startingBalanceMinor), CLOCK, LOGGER);
    }

    private void assertTransferAppliedOnce(EconomyServices economy, String id) throws Exception {
        assertEquals(1, count("SELECT count(*) FROM wallets WHERE player_uuid = '" + A + "'"));
        assertEquals(1, count("SELECT count(*) FROM wallets WHERE player_uuid = '" + B + "'"));
        assertEquals(1, count("SELECT count(*) FROM ledger_entries WHERE transaction_id = 'sys:wallet-init:" + A + "'"
                + " AND type = 'MINT' AND reason = 'wallet.initial' AND amount_minor = " + GRANT));
        assertEquals(1, count("SELECT count(*) FROM ledger_entries WHERE transaction_id = 'sys:wallet-init:" + B + "'"
                + " AND type = 'MINT' AND reason = 'wallet.initial' AND amount_minor = " + GRANT));
        assertEquals(1, count("SELECT count(*) FROM ledger_entries WHERE transaction_id = '" + id + "'"
                + " AND type = 'TRANSFER' AND from_uuid = '" + A + "' AND to_uuid = '" + B + "' AND amount_minor = 200"
                + " AND from_balance_after = " + (GRANT - 200) + " AND to_balance_after = " + (GRANT + 200)));
        assertEquals(3, count("SELECT count(*) FROM ledger_entries"));
        assertEquals(Money.ofMinor(GRANT - 200), balance(economy, A));
        assertEquals(Money.ofMinor(GRANT + 200), balance(economy, B));
    }

    private void assertAuditPasses() throws Exception {
        AuditReport report = await(new LedgerAudit(restarted).run());
        assertEquals(AuditReport.Result.PASS, report.result(), report.toString());
        assertEquals(0, count("SELECT count(*) - count(DISTINCT transaction_id) FROM ledger_entries"));
        assertFalse(restarted.isFailed());
    }

    private int grants() throws Exception {
        return count("SELECT count(*) FROM ledger_entries WHERE reason = 'wallet.initial'");
    }

    private static Money balance(EconomyServices economy, UUID owner) throws Exception {
        return await(economy.wallets().wallet(owner)).orElseThrow().balance();
    }

    private int count(String sql) throws Exception {
        return await(restarted.submit(c -> {
            try (PreparedStatement statement = c.prepareStatement(sql); ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }));
    }

    // Reads the file through a connection of its own, while no manager has it open.
    private int countInFile(String sql) throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file);
             PreparedStatement statement = c.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getInt(1);
        }
    }

    // The failure of a refused request, whether the manager throws at once or fails the future.
    private static Throwable refusal(Supplier<CompletableFuture<?>> request) {
        CompletableFuture<?> future;
        try {
            future = request.get();
        } catch (RuntimeException e) {
            return e;
        }
        return assertThrows(ExecutionException.class, () -> future.get(WAIT_SECONDS, TimeUnit.SECONDS)).getCause();
    }

    // The manager's connection, with every COMMIT counted. When a fault is armed, the next COMMIT
    // is replaced by it, once.
    private Connection breakableCommit(Connection real) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("prepareStatement") && "COMMIT".equals(args[0])) {
                        commits.incrementAndGet();
                        Fault fault = armed.getAndSet(null);
                        if (fault != null) {
                            faultsInjected.incrementAndGet();
                            execute(real, fault == Fault.COMMIT_THEN_FAIL ? "COMMIT" : "ROLLBACK");
                            throw new SQLException("[SQLITE_IOERR] simulated failure reported for COMMIT (" + fault + ")");
                        }
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }
}
