package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link SqliteLedgerRepository} against a real, migrated SQLite database. */
class SqliteLedgerRepositoryTest {

    private static final UUID A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID C = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final Reason REASON = Reason.of("test.entry");

    @TempDir
    Path tempDir;

    private EconomyTestDatabase db;
    private final SqliteLedgerRepository ledger = new SqliteLedgerRepository();

    @BeforeEach
    void open() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        for (UUID id : List.of(A, B, C)) {
            db.addPlayer(id);
            db.exec("INSERT INTO wallets VALUES ('" + id + "', 0, 1, 1)");
        }
    }

    @AfterEach
    void close() {
        db.close();
    }

    @Test
    void insertReturnsTheEntryAsStored() throws Exception {
        NewLedgerEntry mint = mint(TransactionId.of("t:1"), A, 1000, 1000);

        LedgerEntry stored = db.inTransaction(c -> ledger.insert(c, mint));

        assertTrue(stored.entryId() > 0);
        assertEquals(TransactionId.of("t:1"), stored.transactionId());
        assertEquals(Optional.of(LedgerEntryType.MINT), stored.type().known());
        assertEquals(Optional.empty(), stored.from());
        assertEquals(Optional.of(A), stored.to());
        assertEquals(Money.ofMinor(1000), stored.amount());
        assertEquals(REASON, stored.reason());
        assertEquals(OptionalLong.empty(), stored.fromBalanceAfter());
        assertEquals(OptionalLong.of(1000), stored.toBalanceAfter());
        assertEquals(5, stored.createdAt());
        assertEquals(Optional.of(stored), db.submit(c -> ledger.findByTransactionId(c, TransactionId.of("t:1"))));
    }

    @Test
    void eachSupportedTypeRoundTrips() throws Exception {
        LedgerEntry transfer = db.inTransaction(c -> ledger.insert(c, new NewLedgerEntry(TransactionId.of("t:2"),
                LedgerEntryType.TRANSFER, Optional.of(A), Optional.of(B), Money.ofMinor(30), REASON,
                OptionalLong.of(70), OptionalLong.of(30), 5)));
        LedgerEntry sink = db.inTransaction(c -> ledger.insert(c, new NewLedgerEntry(TransactionId.of("t:3"),
                LedgerEntryType.SINK, Optional.of(B), Optional.empty(), Money.ofMinor(10), REASON,
                OptionalLong.of(20), OptionalLong.empty(), 5)));

        assertEquals(Optional.of(LedgerEntryType.TRANSFER), transfer.type().known());
        assertEquals(OptionalLong.of(70), transfer.fromBalanceAfter());
        assertEquals(Optional.empty(), sink.to());
        assertEquals(OptionalLong.of(20), sink.fromBalanceAfter());
    }

    @Test
    void findIsEmptyForAnUnusedId() throws Exception {
        assertEquals(Optional.empty(), db.submit(c -> ledger.findByTransactionId(c, TransactionId.of("none"))));
    }

    @Test
    void aDuplicateTransactionIdIsRefusedByTheDatabase() throws Exception {
        db.inTransaction(c -> ledger.insert(c, mint(TransactionId.of("t:1"), A, 10, 10)));

        Throwable failure = EconomyTestDatabase.rootFailure(
                db.database.inTransaction(c -> ledger.insert(c, mint(TransactionId.of("t:1"), B, 20, 20))));

        assertInstanceOf(SQLException.class, failure);
        assertTrue(failure.getMessage().contains("UNIQUE"), failure.getMessage());
        assertEquals(List.of("1"), db.queryStrings("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void systemIdsAreStoredAndReadBack() throws Exception {
        TransactionId init = TransactionId.walletInit(A);

        db.inTransaction(c -> ledger.insert(c, new NewLedgerEntry(init, LedgerEntryType.MINT, Optional.empty(),
                Optional.of(A), Money.ofMinor(100), Reason.WALLET_INITIAL, OptionalLong.empty(), OptionalLong.of(100), 5)));

        LedgerEntry stored = db.submit(c -> ledger.findByTransactionId(c, init)).orElseThrow();
        assertTrue(stored.transactionId().isSystem());
        assertEquals(Reason.WALLET_INITIAL, stored.reason());
    }

    @Test
    void historyIsNewestFirstForBothSidesWithACursor() throws Exception {
        db.inTransaction(c -> ledger.insert(c, mint(TransactionId.of("h:1"), A, 100, 100)));
        db.inTransaction(c -> ledger.insert(c, mint(TransactionId.of("h:2"), B, 100, 100)));
        db.inTransaction(c -> ledger.insert(c, new NewLedgerEntry(TransactionId.of("h:3"), LedgerEntryType.TRANSFER,
                Optional.of(A), Optional.of(C), Money.ofMinor(40), REASON, OptionalLong.of(60), OptionalLong.of(40), 5)));
        db.inTransaction(c -> ledger.insert(c, new NewLedgerEntry(TransactionId.of("h:4"), LedgerEntryType.TRANSFER,
                Optional.of(C), Optional.of(A), Money.ofMinor(10), REASON, OptionalLong.of(30), OptionalLong.of(70), 5)));

        List<LedgerEntry> first = db.submit(c -> ledger.history(c, A, Long.MAX_VALUE, 2));
        assertEquals(List.of("h:4", "h:3"), ids(first));

        List<LedgerEntry> second = db.submit(c -> ledger.history(c, A, first.getLast().entryId(), 2));
        assertEquals(List.of("h:1"), ids(second));

        assertEquals(List.of("h:2"), ids(db.submit(c -> ledger.history(c, B, Long.MAX_VALUE, 100))));
        assertEquals(List.of(), ids(db.submit(c -> ledger.history(c, B, first.getLast().entryId() - 1, 100))));
    }

    @Test
    void historyLimitsAreChecked() {
        assertThrows(IllegalArgumentException.class, () -> ledger.history(null, A, Long.MAX_VALUE, 0));
        assertThrows(IllegalArgumentException.class, () -> ledger.history(null, A, Long.MAX_VALUE, 101));
        assertThrows(IllegalArgumentException.class, () -> ledger.history(null, A, 0, 10));
    }

    @Test
    void entriesOfATypeThisVersionDoesNotKnowAreReadWithTheirCode() throws Exception {
        // A later migration could add a type; rows of it must still be readable here.
        db.exec("INSERT INTO ledger_entry_types VALUES ('FEE', 1, 0)");
        db.exec("INSERT INTO ledger_entries (transaction_id, type, from_uuid, amount_minor, reason,"
                + " from_balance_after, created_at) VALUES ('Legacy Fee 1', 'FEE', '" + A + "', 5, 'Old Reason', 0, 9)");

        LedgerEntry fee = db.submit(c -> ledger.findByTransactionId(c, TransactionId.stored("Legacy Fee 1"))).orElseThrow();

        assertEquals("FEE", fee.type().code());
        assertEquals(Optional.empty(), fee.type().known());
        assertEquals("Old Reason", fee.reason().code());
        assertEquals(List.of("Legacy Fee 1"), ids(db.submit(c -> ledger.history(c, A, Long.MAX_VALUE, 10))));
    }

    @Test
    void writesFollowTheCallersTransaction() {
        Throwable failure = EconomyTestDatabase.rootFailure(db.database.inTransaction(c -> {
            ledger.insert(c, mint(TransactionId.of("t:1"), A, 10, 10));
            throw new SQLException("caller fails after the insert");
        }));

        assertEquals("caller fails after the insert", failure.getMessage());
        assertThrows(java.util.NoSuchElementException.class,
                () -> db.submit(c -> ledger.findByTransactionId(c, TransactionId.of("t:1"))).orElseThrow());
    }

    private static NewLedgerEntry mint(TransactionId id, UUID to, long amount, long toAfter) {
        return new NewLedgerEntry(id, LedgerEntryType.MINT, Optional.empty(), Optional.of(to), Money.ofMinor(amount),
                REASON, OptionalLong.empty(), OptionalLong.of(toAfter), 5);
    }

    private static List<String> ids(List<LedgerEntry> entries) {
        return entries.stream().map(e -> e.transactionId().value()).toList();
    }
}
