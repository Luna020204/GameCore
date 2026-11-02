package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.database.DatabaseException;
import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.Migration;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import com.ourserver.gamecore.identity.LoginParticipant;
import com.ourserver.gamecore.identity.PlayerAccount;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.ourserver.gamecore.economy.EconomyTestDatabase.LOGGER;
import static com.ourserver.gamecore.economy.EconomyTestDatabase.await;
import static com.ourserver.gamecore.economy.EconomyTestDatabase.rootFailure;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link EconomyServices}: how the pieces are put together, and the startup ledger type check. */
class EconomyServicesTest {

    private static final UUID A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final long NOW = Instant.parse("2026-11-01T12:00:00Z").toEpochMilli();
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC);
    private static final long GRANT = 500;
    private static final Reason PAY = Reason.of("test.pay");

    @TempDir
    Path tempDir;

    private EconomyTestDatabase db;
    private DatabaseManager other;

    @AfterEach
    void close() throws Exception {
        if (db != null) {
            assertEquals(0, db.walletsOutOfBalance());
            assertEquals(0, db.supplyDifference());
            assertFalse(db.database.isFailed());
            db.close();
        }
        if (other != null) {
            other.close();
        }
    }

    // --- building ---

    @Test
    void createBuildsTheServicesWithoutTouchingTheDatabase() throws Exception {
        db = EconomyTestDatabase.open(tempDir);

        EconomyServices economy = EconomyServices.create(db.database, new EconomySettings(GRANT), CLOCK, LOGGER);

        assertNotNull(economy.wallets());
        assertNotNull(economy.loginParticipant());
        assertEquals(0, count("SELECT count(*) FROM wallets"));
        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void everyArgumentIsRequired() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        EconomySettings settings = new EconomySettings(0);

        assertThrows(NullPointerException.class, () -> EconomyServices.create(null, settings, CLOCK, LOGGER));
        assertThrows(NullPointerException.class, () -> EconomyServices.create(db.database, null, CLOCK, LOGGER));
        assertThrows(NullPointerException.class, () -> EconomyServices.create(db.database, settings, null, LOGGER));
        assertThrows(NullPointerException.class, () -> EconomyServices.create(db.database, settings, CLOCK, null));
    }

    @Test
    void theSameWalletServiceIsReturnedEveryTime() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        EconomyServices economy = EconomyServices.create(db.database, new EconomySettings(0), CLOCK, LOGGER);

        assertSame(economy.wallets(), economy.wallets());
    }

    @Test
    void theSameLoginParticipantIsReturnedEveryTime() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        EconomyServices economy = EconomyServices.create(db.database, new EconomySettings(0), CLOCK, LOGGER);

        assertSame(economy.loginParticipant(), economy.loginParticipant());
    }

    // --- one provisioner for both paths ---

    @Test
    void aWalletCreatedAtLoginIsUsedByTheWalletService() throws Exception {
        EconomyServices economy = openWithPlayers(GRANT);

        login(economy.loginParticipant(), A);
        login(economy.loginParticipant(), B);
        WalletResult result = await(economy.wallets().transfer(TransactionId.of("t1"), A, B, Money.ofMinor(100), PAY));

        assertInstanceOf(WalletResult.Applied.class, result);
        assertEquals(Money.ofMinor(GRANT - 100), balance(economy, A));
        assertEquals(Money.ofMinor(GRANT + 100), balance(economy, B));
        assertEquals(2, grants());
    }

    @Test
    void aTransactionBeforeTheFirstLoginIsRefusedAndTheLoginStillPaysOnce() throws Exception {
        EconomyServices economy = openWithPlayers(GRANT);
        TransactionId id = TransactionId.of("m1");

        WalletResult.Rejected refused = assertInstanceOf(WalletResult.Rejected.class,
                await(economy.wallets().mint(id, A, Money.ofMinor(100), PAY)));
        assertEquals(RejectReason.NO_WALLET, refused.reason());
        assertTrue(await(economy.wallets().wallet(A)).isEmpty());
        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));

        login(economy.loginParticipant(), A);
        login(economy.loginParticipant(), A);
        assertEquals(Money.ofMinor(GRANT), balance(economy, A));

        // The refusal did not use the ID up.
        assertInstanceOf(WalletResult.Applied.class, await(economy.wallets().mint(id, A, Money.ofMinor(100), PAY)));
        assertInstanceOf(WalletResult.AlreadyApplied.class, await(economy.wallets().mint(id, A, Money.ofMinor(100), PAY)));
        login(economy.loginParticipant(), A);

        assertEquals(Money.ofMinor(GRANT + 100), balance(economy, A));
        assertEquals(1, grants());
    }

    @Test
    void neitherLoginsNorTransactionsPayTheGrantTwice() throws Exception {
        EconomyServices economy = openWithPlayers(GRANT);

        login(economy.loginParticipant(), A);
        login(economy.loginParticipant(), B);
        await(economy.wallets().mint(TransactionId.of("m1"), B, Money.ofMinor(1), PAY));
        for (int i = 0; i < 3; i++) {
            login(economy.loginParticipant(), A);
            login(economy.loginParticipant(), B);
            await(economy.wallets().transfer(TransactionId.of("t" + i), A, B, Money.ofMinor(1), PAY));
        }

        assertEquals(List.of("sys:wallet-init:" + A, "sys:wallet-init:" + B),
                db.queryStrings("SELECT transaction_id FROM ledger_entries WHERE reason = 'wallet.initial'"
                        + " ORDER BY transaction_id"));
        assertEquals(Money.ofMinor(GRANT - 3), balance(economy, A));
        assertEquals(Money.ofMinor(GRANT + 1 + 3), balance(economy, B));
    }

    @Test
    void aZeroStartingBalanceCreatesAnEmptyWalletAtLoginAndNoneInATransaction() throws Exception {
        EconomyServices economy = openWithPlayers(0);

        login(economy.loginParticipant(), A);
        WalletResult.Rejected refused = assertInstanceOf(WalletResult.Rejected.class,
                await(economy.wallets().transfer(TransactionId.of("t1"), B, A, Money.ofMinor(1), PAY)));

        assertEquals(RejectReason.NO_WALLET, refused.reason());
        assertEquals(Money.ZERO, balance(economy, A));
        assertTrue(await(economy.wallets().wallet(B)).isEmpty(), "the refused transfer created no wallet");
        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void aPositiveStartingBalanceIsPaidAtLoginAndCanThenBeSpent() throws Exception {
        EconomyServices economy = openWithPlayers(GRANT);

        login(economy.loginParticipant(), A);
        login(economy.loginParticipant(), B);
        assertInstanceOf(WalletResult.Applied.class,
                await(economy.wallets().sink(TransactionId.of("s1"), B, Money.ofMinor(GRANT), PAY)));

        assertEquals(Money.ofMinor(GRANT), balance(economy, A));
        assertEquals(Money.ZERO, balance(economy, B));
        assertEquals(2, grants());
    }

    // --- ledger type check ---

    @Test
    void theLedgerTypeCheckPassesOnAMigratedDatabase() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        EconomyServices economy = EconomyServices.create(db.database, new EconomySettings(0), CLOCK, LOGGER);

        CompletableFuture<Void> check = economy.verifyLedgerTypes();

        assertEquals(null, await(check));
        assertFalse(check.isCompletedExceptionally());
    }

    @Test
    void aLedgerTypeMismatchFailsTheCheck() throws Exception {
        other = bareDatabase("CREATE TABLE ledger_entry_types (type TEXT PRIMARY KEY, has_from INTEGER, has_to INTEGER)",
                "INSERT INTO ledger_entry_types VALUES ('MINT', 1, 1), ('SINK', 1, 0)");
        EconomyServices economy = EconomyServices.create(other, new EconomySettings(0), CLOCK, LOGGER);

        CompletableFuture<Void> check = economy.verifyLedgerTypes();

        IllegalStateException failure = assertInstanceOf(IllegalStateException.class, rootFailure(check));
        assertTrue(failure.getMessage().contains("MINT has has_from=true"), failure.getMessage());
        assertTrue(failure.getMessage().contains("TRANSFER is missing"), failure.getMessage());
        assertTrue(check.isCompletedExceptionally());
    }

    @Test
    void aDatabaseWithoutTheLedgerFailsTheCheck() throws Exception {
        // Migrated to V1 only, by a runner of our own, so nothing adds V2 behind the test's back.
        Migration v1 = Migrations.all().getFirst();
        assertEquals(1, v1.version());
        other = new DatabaseManager(tempDir.resolve("v1.db"), LOGGER);
        await(other.open());
        await(new MigrationRunner(List.of(v1), CLOCK, LOGGER).migrate(other));
        EconomyServices economy = EconomyServices.create(other, new EconomySettings(0), CLOCK, LOGGER);

        CompletableFuture<Void> check = economy.verifyLedgerTypes();

        Throwable failure = assertThrows(java.util.concurrent.ExecutionException.class,
                () -> check.get(EconomyTestDatabase.WAIT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)).getCause();
        assertInstanceOf(DatabaseException.class, failure);
        assertTrue(rootFailure(check).getMessage().contains("ledger_entry_types"), rootFailure(check).getMessage());
        assertFalse(other.isFailed());
    }

    // --- helpers ---

    private EconomyServices openWithPlayers(long startingBalanceMinor) throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        db.addPlayer(A);
        db.addPlayer(B);
        return EconomyServices.create(db.database, new EconomySettings(startingBalanceMinor), CLOCK, LOGGER);
    }

    // The participant on its own, in a transaction of the test's rather than through the login flow.
    private void login(LoginParticipant participant, UUID id) throws Exception {
        db.inTransaction(connection -> {
            participant.onLogin(connection, new PlayerAccount(id, "p" + id.toString().substring(0, 8), 1, NOW), false);
            return null;
        });
    }

    private DatabaseManager bareDatabase(String... statements) throws Exception {
        DatabaseManager bare = new DatabaseManager(tempDir.resolve("bare.db"), LOGGER);
        await(bare.open());
        await(bare.submit(connection -> {
            for (String sql : statements) {
                EconomyTestDatabase.run(connection, sql);
            }
            return null;
        }));
        return bare;
    }

    private static Money balance(EconomyServices economy, UUID owner) throws Exception {
        return await(economy.wallets().wallet(owner)).orElseThrow().balance();
    }

    private long grants() throws Exception {
        return count("SELECT count(*) FROM ledger_entries WHERE reason = 'wallet.initial'"
                + " AND transaction_id = 'sys:wallet-init:' || to_uuid AND type = 'MINT'");
    }

    private long count(String sql) throws Exception {
        return Long.parseLong(db.queryStrings(sql).getFirst());
    }
}
