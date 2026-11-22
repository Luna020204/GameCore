package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.identity.PlayerAccount;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.ourserver.gamecore.economy.EconomyTestDatabase.rootFailure;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WalletLoginParticipant} inside a transaction shaped like the login record: the account is
 * written, then the participant runs on the same connection. The whole login path is in
 * GameCoreEconomyLoginTest.
 */
class WalletLoginParticipantTest {

    private static final UUID A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID GHOST = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final long NOW = Instant.parse("2026-11-01T12:00:00Z").toEpochMilli();
    private static final long GRANT = 500;

    @TempDir
    Path tempDir;

    private EconomyTestDatabase db;

    @BeforeEach
    void open() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
    }

    @AfterEach
    void close() throws Exception {
        assertEquals(0, db.walletsOutOfBalance());
        assertEquals(0, db.supplyDifference());
        assertFalse(db.database.isFailed());
        db.close();
    }

    // --- logins that succeed ---

    @Test
    void aFirstLoginCreatesTheWallet() throws Exception {
        assertTrue(login(participant(GRANT), A, NOW));

        Wallet wallet = wallet(A).orElseThrow();
        assertEquals(NOW, wallet.createdAt());
        assertEquals(1, count("SELECT count(*) FROM wallets"));
    }

    @Test
    void aZeroStartingBalanceCreatesOnlyTheWallet() throws Exception {
        login(participant(0), A, NOW);

        assertEquals(Money.ZERO, balance(A));
        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void aPositiveStartingBalanceIsPaidOnceWithOneMint() throws Exception {
        login(participant(GRANT), A, NOW);

        assertEquals(Money.ofMinor(GRANT), balance(A));
        assertEquals(List.of("sys:wallet-init:" + A + " MINT wallet.initial " + GRANT),
                db.queryStrings("SELECT transaction_id || ' ' || type || ' ' || reason || ' ' || amount_minor"
                        + " FROM ledger_entries"));
    }

    @Test
    void aPlayerWhoAlreadyHasAWalletGetsNothingMore() throws Exception {
        // The wallet came from elsewhere first, for example a transfer while the player was offline.
        db.addPlayer(A);
        db.inTransaction(connection -> new WalletProvisioner(new EconomySettings(GRANT)).ensureWallet(connection, A, 1));

        assertFalse(login(participant(GRANT), A, NOW));

        assertEquals(Money.ofMinor(GRANT), balance(A));
        assertEquals(1, grants());
    }

    @Test
    void repeatedLoginsPayOnlyOnce() throws Exception {
        WalletLoginParticipant participant = participant(GRANT);

        for (int i = 0; i < 5; i++) {
            login(participant, A, NOW + i);
        }

        assertEquals(Money.ofMinor(GRANT), balance(A));
        assertEquals(1, grants());
        assertEquals(1, count("SELECT count(*) FROM wallets"));
    }

    @Test
    void aChangedStartingBalanceIsNotPaidOnLaterLogins() throws Exception {
        login(participant(GRANT), A, NOW);

        login(participant(9_999), A, NOW + 1);

        assertEquals(Money.ofMinor(GRANT), balance(A));
        assertEquals(1, grants());
    }

    @Test
    void differentPlayersGetTheirOwnWallets() throws Exception {
        WalletLoginParticipant participant = participant(GRANT);

        login(participant, A, NOW);
        login(participant, B, NOW);

        assertEquals(Money.ofMinor(GRANT), balance(A));
        assertEquals(Money.ofMinor(GRANT), balance(B));
        assertEquals(2, grants());
    }

    // --- logins that fail ---

    @Test
    void aLoginWithoutAStoredAccountFails() {
        CompletableFuture<Void> work = db.database.inTransaction(connection -> {
            participant(GRANT).onLogin(connection, account(GHOST, NOW), true);
            return null;
        });

        IllegalStateException e = assertInstanceOf(IllegalStateException.class, rootFailure(work));
        assertTrue(e.getMessage().contains(GHOST.toString()), e.getMessage());
    }

    @Test
    void aLoginWithoutAStoredAccountCreatesNothing() throws Exception {
        for (long grant : new long[] {0, GRANT}) {
            CompletableFuture<Void> work = db.database.inTransaction(connection -> {
                participant(grant).onLogin(connection, account(GHOST, NOW), true);
                return null;
            });
            rootFailure(work);
        }

        assertEquals(0, count("SELECT count(*) FROM wallets"));
        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void aFailedGrantEntryRollsTheWholeLoginBack() throws Exception {
        SqliteLedgerRepository real = new SqliteLedgerRepository();
        LedgerRepository failing = new LedgerRepository() {
            @Override
            public Optional<LedgerEntry> findByTransactionId(Connection connection, TransactionId id) throws SQLException {
                return real.findByTransactionId(connection, id);
            }

            @Override
            public LedgerEntry insert(Connection connection, NewLedgerEntry entry) throws SQLException {
                throw new SQLException("ledger insert fails (test)");
            }

            @Override
            public List<LedgerEntry> history(Connection connection, UUID owner, long beforeEntryId, int limit)
                    throws SQLException {
                return real.history(connection, owner, beforeEntryId, limit);
            }
        };
        WalletLoginParticipant participant = new WalletLoginParticipant(
                new WalletProvisioner(new EconomySettings(GRANT), new SqliteWalletRepository(), failing));

        assertEquals("ledger insert fails (test)", rootFailure(startLogin(participant, A, NOW)).getMessage());

        assertNothingStored();
    }

    @Test
    void aDatabaseErrorIsPassedOnWithoutAPartialGrant() throws Exception {
        WalletProvisioner real = new WalletProvisioner(new EconomySettings(GRANT));
        // Fails after the wallet and grant were written, before the login transaction ends.
        WalletProvisioning failsAfterGrant = new WalletProvisioning() {
            @Override
            public Provisioned ensureWallet(Connection connection, UUID owner, long now) throws SQLException {
                real.ensureWallet(connection, owner, now);
                throw new SQLException("database error after the grant (test)");
            }

            @Override
            public Lookup findWallet(Connection connection, UUID owner) throws SQLException {
                return real.findWallet(connection, owner);
            }
        };

        Throwable failure = rootFailure(startLogin(new WalletLoginParticipant(failsAfterGrant), A, NOW));

        assertInstanceOf(SQLException.class, failure);
        assertNothingStored();
        // The next login creates the wallet and pays exactly once.
        login(participant(GRANT), A, NOW + 1);
        assertEquals(1, grants());
    }

    @Test
    void aFailureLaterInTheLoginRollsTheWalletAndGrantBack() throws Exception {
        CompletableFuture<Void> work = db.database.inTransaction(connection -> {
            recordAccount(connection, A, NOW);
            participant(GRANT).onLogin(connection, account(A, NOW), true);
            throw new IllegalStateException("the login fails after the participant (test)");
        });

        assertEquals("the login fails after the participant (test)", rootFailure(work).getMessage());
        assertNothingStored();
    }

    // --- the caller's transaction ---

    @Test
    void theParticipantCommitsNothingOfItsOwn() throws Exception {
        CompletableFuture<Void> work = db.database.inTransaction(connection -> {
            recordAccount(connection, A, NOW);
            participant(GRANT).onLogin(connection, account(A, NOW), true);
            throw new IllegalStateException("rolled back on purpose (test)");
        });
        rootFailure(work);

        // Read through a connection of our own, outside the manager: nothing reached the file.
        try (Connection outside = DriverManager.getConnection("jdbc:sqlite:" + EconomyTestDatabase.file(tempDir));
             PreparedStatement statement = outside.prepareStatement(
                     "SELECT (SELECT count(*) FROM players) + (SELECT count(*) FROM wallets)"
                             + " + (SELECT count(*) FROM ledger_entries)");
             ResultSet result = statement.executeQuery()) {
            assertTrue(result.next());
            assertEquals(0, result.getLong(1));
        }
    }

    @Test
    void rollingBackTheLoginRemovesTheWalletAndItsMint() throws Exception {
        login(participant(GRANT), B, NOW);

        CompletableFuture<Void> work = db.database.inTransaction(connection -> {
            recordAccount(connection, A, NOW);
            participant(GRANT).onLogin(connection, account(A, NOW), true);
            throw new IllegalStateException("rolled back on purpose (test)");
        });
        rootFailure(work);

        assertEquals(Optional.empty(), wallet(A));
        assertEquals(List.of("sys:wallet-init:" + B), db.queryStrings("SELECT transaction_id FROM ledger_entries"));
    }

    @Test
    void twoCallsInOneLoginCreateOneWalletAndOneGrant() throws Exception {
        WalletLoginParticipant participant = participant(GRANT);

        db.inTransaction(connection -> {
            recordAccount(connection, A, NOW);
            participant.onLogin(connection, account(A, NOW), true);
            participant.onLogin(connection, account(A, NOW), true);
            return null;
        });

        assertEquals(Money.ofMinor(GRANT), balance(A));
        assertEquals(1, count("SELECT count(*) FROM wallets"));
        assertEquals(1, grants());
    }

    @Test
    void theWalletIsCreatedAtTheLoginTime() throws Exception {
        login(participant(GRANT), A, NOW + 42);

        assertEquals(NOW + 42, wallet(A).orElseThrow().createdAt());
        assertEquals(List.of(String.valueOf(NOW + 42)), db.queryStrings("SELECT created_at FROM ledger_entries"));
    }

    @Test
    void argumentsAreRequired() {
        assertThrows(NullPointerException.class, () -> new WalletLoginParticipant(null));
        CompletableFuture<Void> work = db.database.inTransaction(connection -> {
            participant(0).onLogin(connection, null, true);
            return null;
        });
        assertInstanceOf(NullPointerException.class, rootFailure(work));
    }

    // --- helpers ---

    private static WalletLoginParticipant participant(long startingBalanceMinor) {
        return new WalletLoginParticipant(new WalletProvisioner(new EconomySettings(startingBalanceMinor)));
    }

    private static PlayerAccount account(UUID id, long seenAt) {
        return new PlayerAccount(id, "p" + id.toString().substring(0, 8), 1, seenAt);
    }

    /** Records a login the way the account service does, then runs the participant; true if the account is new. */
    private boolean login(WalletLoginParticipant participant, UUID id, long seenAt) throws Exception {
        return EconomyTestDatabase.await(startLogin(participant, id, seenAt));
    }

    private CompletableFuture<Boolean> startLogin(WalletLoginParticipant participant, UUID id, long seenAt) {
        return db.database.inTransaction(connection -> {
            boolean newAccount = recordAccount(connection, id, seenAt);
            participant.onLogin(connection, account(id, seenAt), newAccount);
            return newAccount;
        });
    }

    // Insert the account, or update it if it exists, as PlayerAccountService.startLogin does.
    private static boolean recordAccount(Connection connection, UUID id, long seenAt) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO players"
                + " (player_uuid, last_known_name, first_seen_at, last_seen_at) VALUES (?, ?, 1, ?)"
                + " ON CONFLICT (player_uuid) DO NOTHING")) {
            insert.setString(1, id.toString());
            insert.setString(2, "p" + id.toString().substring(0, 8));
            insert.setLong(3, seenAt);
            if (insert.executeUpdate() == 1) {
                return true;
            }
        }
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE players SET last_seen_at = ? WHERE player_uuid = ?")) {
            update.setLong(1, seenAt);
            update.setString(2, id.toString());
            update.executeUpdate();
        }
        return false;
    }

    private void assertNothingStored() throws Exception {
        assertEquals(0, count("SELECT count(*) FROM players"));
        assertEquals(0, count("SELECT count(*) FROM wallets"));
        assertEquals(0, count("SELECT count(*) FROM ledger_entries"));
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
}
