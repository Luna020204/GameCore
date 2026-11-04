package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.database.SqlWork;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link SqliteWalletRepository} against a real, migrated SQLite database. */
class SqliteWalletRepositoryTest {

    private static final UUID A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID GHOST = UUID.fromString("33333333-3333-4333-8333-333333333333");

    @TempDir
    Path tempDir;

    private EconomyTestDatabase db;
    private final SqliteWalletRepository wallets = new SqliteWalletRepository();

    @BeforeEach
    void open() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        db.addPlayer(A);
    }

    @AfterEach
    void close() {
        db.close();
    }

    // One write in its own transaction, as the primitive the assertions take.
    private boolean write(SqlWork<Boolean> work) throws Exception {
        return db.inTransaction(work);
    }

    @Test
    void aNewWalletIsEmptyAndCreatedOnlyOnce() throws Exception {
        assertTrue(write(c -> wallets.insertIfAbsent(c, A, 1000)));
        assertFalse(write(c -> wallets.insertIfAbsent(c, A, 2000)));

        assertEquals(Optional.of(new Wallet(A, Money.ZERO, 1000, 1000)), db.submit(c -> wallets.find(c, A)));
    }

    @Test
    void findIsEmptyWithoutAWallet() throws Exception {
        assertEquals(Optional.empty(), db.submit(c -> wallets.find(c, A)));
    }

    @Test
    void aWalletNeedsAPlayerAccount() {
        Throwable failure = EconomyTestDatabase.rootFailure(db.database.submit(c -> wallets.insertIfAbsent(c, GHOST, 1)));

        assertInstanceOf(SQLException.class, failure);
        assertTrue(failure.getMessage().contains("FOREIGN KEY"), failure.getMessage());
    }

    @Test
    void debitChangesTheBalanceOnlyWhenItIsCovered() throws Exception {
        db.inTransaction(c -> wallets.insertIfAbsent(c, A, 1000));
        db.inTransaction(c -> wallets.credit(c, A, Money.ofMinor(500), 1100));

        assertTrue(write(c -> wallets.debit(c, A, Money.ofMinor(200), 1200)));
        assertFalse(write(c -> wallets.debit(c, A, Money.ofMinor(301), 1300)));
        assertTrue(write(c -> wallets.debit(c, A, Money.ofMinor(300), 1400)));
        assertFalse(write(c -> wallets.debit(c, A, Money.ofMinor(1), 1500)));

        assertEquals(new Wallet(A, Money.ZERO, 1000, 1400), db.submit(c -> wallets.find(c, A)).orElseThrow());
    }

    @Test
    void creditStopsAtTheMaximumBalance() throws Exception {
        db.inTransaction(c -> wallets.insertIfAbsent(c, A, 1000));

        assertTrue(write(c -> wallets.credit(c, A, Money.ofMinor(Money.MAX_MINOR - 1), 1100)));
        assertFalse(write(c -> wallets.credit(c, A, Money.ofMinor(2), 1200)));
        assertTrue(write(c -> wallets.credit(c, A, Money.ofMinor(1), 1300)));
        assertFalse(write(c -> wallets.credit(c, A, Money.ofMinor(1), 1400)));

        assertEquals(Money.ofMinor(Money.MAX_MINOR), db.submit(c -> wallets.find(c, A)).orElseThrow().balance());
    }

    @Test
    void theDatabaseLimitIsTheSameAsMoneyMaximum() throws Exception {
        db.inTransaction(c -> wallets.insertIfAbsent(c, A, 1000));

        db.exec("UPDATE wallets SET balance_minor = " + Money.MAX_MINOR + " WHERE player_uuid = '" + A + "'");
        Throwable above = EconomyTestDatabase.rootFailure(db.database.submit(c -> {
            EconomyTestDatabase.run(c, "UPDATE wallets SET balance_minor = " + (Money.MAX_MINOR + 1)
                    + " WHERE player_uuid = '" + A + "'");
            return null;
        }));
        assertTrue(above.getMessage().contains("CHECK"), above.getMessage());
    }

    @Test
    void creditAndDebitOfAMissingWalletChangeNothing() throws Exception {
        assertFalse(write(c -> wallets.credit(c, A, Money.ofMinor(1), 1)));
        assertFalse(write(c -> wallets.debit(c, A, Money.ofMinor(1), 1)));
        assertEquals(List.of("0"), db.queryStrings("SELECT count(*) FROM wallets"));
    }

    @Test
    void updatedAtNeverGoesBack() throws Exception {
        db.inTransaction(c -> wallets.insertIfAbsent(c, A, 1000));
        db.inTransaction(c -> wallets.credit(c, A, Money.ofMinor(5), 2000));
        db.inTransaction(c -> wallets.credit(c, A, Money.ofMinor(5), 1500));

        Wallet wallet = db.submit(c -> wallets.find(c, A)).orElseThrow();
        assertEquals(2000, wallet.updatedAt());
        assertEquals(Money.ofMinor(10), wallet.balance());
    }

    @Test
    void writesFollowTheCallersTransaction() {
        Throwable failure = EconomyTestDatabase.rootFailure(db.database.inTransaction(c -> {
            wallets.insertIfAbsent(c, A, 1000);
            wallets.credit(c, A, Money.ofMinor(100), 1000);
            throw new SQLException("caller fails after the writes");
        }));

        assertEquals("caller fails after the writes", failure.getMessage());
        assertThrows(java.util.NoSuchElementException.class,
                () -> db.submit(c -> wallets.find(c, A)).orElseThrow());
    }
}
