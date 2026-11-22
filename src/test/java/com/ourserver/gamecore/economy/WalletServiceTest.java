package com.ourserver.gamecore.economy;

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
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import static com.ourserver.gamecore.economy.EconomyTestDatabase.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link WalletService} behaviour on a real, migrated SQLite database. */
class WalletServiceTest {

    private static final UUID A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID GHOST = UUID.fromString("33333333-3333-4333-8333-333333333333");
    /** Has an account but has never logged in since wallets were introduced. */
    private static final UUID NEVER = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final long NOW = Instant.parse("2026-10-28T12:00:00Z").toEpochMilli();
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC);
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
        db.addPlayer(NEVER);
        provisioning = new TestWalletProvisioning(Money.ZERO);
        db.login(provisioning, A, B);
        service = new WalletService(db.database, provisioning, CLOCK);
    }

    @AfterEach
    void close() throws Exception {
        assertConsistent();
        db.close();
    }

    // --- applying ---

    @Test
    void mintAddsToAnExistingWalletAndRecordsOneEntry() throws Exception {
        WalletResult.Applied applied = applied(service.mint(id("m1"), A, coins(10), PAY));

        assertEquals(Optional.of(LedgerEntryType.MINT), applied.entry().type().known());
        assertEquals(Optional.empty(), applied.entry().from());
        assertEquals(Optional.of(A), applied.entry().to());
        assertEquals(OptionalLong.of(1000), applied.entry().toBalanceAfter());
        assertEquals(NOW, applied.entry().createdAt());
        assertEquals(Money.ofMinor(1000), balance(A));
    }

    @Test
    void sinkAndTransferMoveTheAmountAndRecordBalancesAfter() throws Exception {
        applied(service.mint(id("m1"), A, coins(10), PAY));

        LedgerEntry transfer = applied(service.transfer(id("t1"), A, B, coins(3), PAY)).entry();
        LedgerEntry sink = applied(service.sink(id("s1"), B, coins(1), PAY)).entry();

        assertEquals(OptionalLong.of(700), transfer.fromBalanceAfter());
        assertEquals(OptionalLong.of(300), transfer.toBalanceAfter());
        assertEquals(OptionalLong.of(200), sink.fromBalanceAfter());
        assertEquals(Money.ofMinor(700), balance(A));
        assertEquals(Money.ofMinor(200), balance(B));
    }

    @Test
    void aTransactionNeverPaysTheInitialGrant() throws Exception {
        service = new WalletService(db.database, new TestWalletProvisioning(coins(1)), CLOCK);

        LedgerEntry mint = applied(service.mint(id("m1"), A, coins(10), PAY)).entry();
        assertRejected(RejectReason.NO_WALLET, service.mint(id("m2"), NEVER, coins(10), PAY));

        // A's wallet came from a login with a grant of zero; the service's configured grant plays no part.
        assertEquals(OptionalLong.of(1000), mint.toBalanceAfter());
        assertEquals(Money.ofMinor(1000), balance(A));
        assertEquals(List.of("m1"), ledgerIds());
    }

    @Test
    void reachingTheMaximumExactlyIsAllowed() throws Exception {
        applied(service.mint(id("m1"), A, Money.ofMinor(Money.MAX_MINOR - 1), PAY));

        applied(service.mint(id("m2"), A, Money.ofMinor(1), PAY));

        assertEquals(Money.ofMinor(Money.MAX_MINOR), balance(A));
    }

    // --- idempotency ---

    @Test
    void theSameRequestWithTheSameIdIsAppliedOnce() throws Exception {
        LedgerEntry first = applied(service.mint(id("m1"), A, coins(10), PAY)).entry();

        WalletResult again = await(service.mint(id("m1"), A, coins(10), PAY));

        assertEquals(new WalletResult.AlreadyApplied(first), again);
        assertEquals(Money.ofMinor(1000), balance(A));
        assertEquals(List.of("m1"), ledgerIds());
    }

    @Test
    void reusingAnIdForADifferentRequestIsAConflict() throws Exception {
        applied(service.mint(id("m1"), A, coins(10), PAY));
        applied(service.transfer(id("t1"), A, B, coins(2), PAY));

        assertRejected(RejectReason.TRANSACTION_ID_CONFLICT, service.mint(id("m1"), A, coins(11), PAY));
        assertRejected(RejectReason.TRANSACTION_ID_CONFLICT, service.mint(id("m1"), B, coins(10), PAY));
        assertRejected(RejectReason.TRANSACTION_ID_CONFLICT, service.mint(id("m1"), A, coins(10), Reason.of("test.other")));
        assertRejected(RejectReason.TRANSACTION_ID_CONFLICT, service.sink(id("m1"), A, coins(10), PAY));
        assertRejected(RejectReason.TRANSACTION_ID_CONFLICT, service.transfer(id("t1"), B, A, coins(2), PAY));

        assertEquals(Money.ofMinor(800), balance(A));
        assertEquals(Money.ofMinor(200), balance(B));
        assertEquals(List.of("m1", "t1"), ledgerIds());
    }

    @Test
    void anAppliedIdStaysAppliedEvenWhenTheBalanceNoLongerCoversIt() throws Exception {
        applied(service.mint(id("m1"), A, coins(1), PAY));
        LedgerEntry sink = applied(service.sink(id("s1"), A, coins(1), PAY)).entry();

        assertEquals(new WalletResult.AlreadyApplied(sink), await(service.sink(id("s1"), A, coins(1), PAY)));
    }

    @Test
    void aRefusedIdIsNotUsedUpAndCanSucceedLater() throws Exception {
        assertRejected(RejectReason.INSUFFICIENT_FUNDS, service.sink(id("s1"), A, coins(1), PAY));
        applied(service.mint(id("m1"), A, coins(1), PAY));

        applied(service.sink(id("s1"), A, coins(1), PAY));

        assertEquals(Money.ZERO, balance(A));
    }

    // --- refusals ---

    @Test
    void insufficientFundsChangesNothing() throws Exception {
        applied(service.mint(id("m1"), A, coins(1), PAY));

        assertRejected(RejectReason.INSUFFICIENT_FUNDS, service.sink(id("s1"), A, coins(2), PAY));
        assertRejected(RejectReason.INSUFFICIENT_FUNDS, service.transfer(id("t1"), A, B, coins(2), PAY));

        assertEquals(Money.ofMinor(100), balance(A));
        assertEquals(Money.ZERO, balance(B));
        assertEquals(List.of("m1"), ledgerIds());
    }

    @Test
    void goingAboveTheMaximumIsRefusedForBothSides() throws Exception {
        applied(service.mint(id("m1"), A, Money.ofMinor(Money.MAX_MINOR), PAY));
        applied(service.mint(id("m2"), B, coins(1), PAY));

        assertRejected(RejectReason.BALANCE_LIMIT, service.mint(id("m3"), A, Money.ofMinor(1), PAY));
        assertRejected(RejectReason.BALANCE_LIMIT, service.transfer(id("t1"), B, A, Money.ofMinor(1), PAY));

        assertEquals(Money.ofMinor(Money.MAX_MINOR), balance(A));
        assertEquals(Money.ofMinor(100), balance(B));
    }

    @Test
    void zeroAndSelfTransfersAreRefusedWithoutDatabaseWork() throws Exception {
        assertRejected(RejectReason.INVALID_AMOUNT, service.mint(id("z1"), A, Money.ZERO, PAY));
        assertRejected(RejectReason.SAME_ACCOUNT, service.transfer(id("x1"), A, A, coins(1), PAY));

        assertEquals(List.of("2"), db.queryStrings("SELECT count(*) FROM wallets"));
        assertEquals(List.of(), ledgerIds());
    }

    @Test
    void aUuidWithoutAnAccountGetsNoWallet() throws Exception {
        applied(service.mint(id("seed"), A, coins(5), PAY));
        List<String> before = allRows();

        assertRejected(RejectReason.UNKNOWN_PLAYER, service.mint(id("m1"), GHOST, coins(1), PAY));
        assertRejected(RejectReason.UNKNOWN_PLAYER, service.sink(id("s1"), GHOST, coins(1), PAY));
        assertRejected(RejectReason.UNKNOWN_PLAYER, service.transfer(id("t1"), A, GHOST, coins(1), PAY));
        assertRejected(RejectReason.UNKNOWN_PLAYER, service.transfer(id("t2"), GHOST, A, coins(1), PAY));

        assertEquals(before, allRows());
    }

    @Test
    void aRefusalLeavesNoWalletOrInitialGrantBehind() throws Exception {
        service = new WalletService(db.database, new TestWalletProvisioning(coins(1)), CLOCK);

        assertRejected(RejectReason.NO_WALLET, service.sink(id("s1"), NEVER, coins(5), PAY));
        assertRejected(RejectReason.NO_WALLET, service.mint(id("m1"), NEVER, Money.ofMinor(Money.MAX_MINOR), PAY));

        assertEquals(Optional.empty(), await(service.wallet(NEVER)));
        assertEquals(List.of(), ledgerIds());
    }

    // --- accounts without a wallet ---

    @Test
    void mintToAnAccountWithoutAWalletIsRefused() throws Exception {
        assertRefusedAndNothingChanged(RejectReason.NO_WALLET, () -> service.mint(id("x"), NEVER, coins(1), PAY));
    }

    @Test
    void sinkFromAnAccountWithoutAWalletIsRefused() throws Exception {
        assertRefusedAndNothingChanged(RejectReason.NO_WALLET, () -> service.sink(id("x"), NEVER, coins(1), PAY));
    }

    @Test
    void transferFromAnAccountWithoutAWalletIsRefused() throws Exception {
        applied(service.mint(id("seed"), A, coins(5), PAY));

        assertRefusedAndNothingChanged(RejectReason.NO_WALLET, () -> service.transfer(id("x"), NEVER, A, coins(1), PAY));
    }

    @Test
    void transferToAnAccountWithoutAWalletMovesNothing() throws Exception {
        applied(service.mint(id("seed"), A, coins(5), PAY));

        assertRefusedAndNothingChanged(RejectReason.NO_WALLET, () -> service.transfer(id("x"), A, NEVER, coins(1), PAY));

        assertEquals(Money.ofMinor(500), balance(A));
    }

    @Test
    void transferBetweenTwoAccountsWithoutWalletsIsRefused() throws Exception {
        UUID alsoNever = UUID.fromString("55555555-5555-4555-8555-555555555555");
        db.addPlayer(alsoNever);

        assertRefusedAndNothingChanged(RejectReason.NO_WALLET, () -> service.transfer(id("x"), NEVER, alsoNever, coins(1), PAY));
    }

    @Test
    void thePayerIsCheckedFirstWhenBothSidesAreMissing() throws Exception {
        assertRefusedAndNothingChanged(RejectReason.NO_WALLET, () -> service.transfer(id("x"), NEVER, GHOST, coins(1), PAY));
        assertRefusedAndNothingChanged(RejectReason.UNKNOWN_PLAYER, () -> service.transfer(id("y"), GHOST, NEVER, coins(1), PAY));
    }

    @Test
    void aRefusalForAMissingWalletLeavesTheIdFreeUntilTheLoginCreatesIt() throws Exception {
        assertRejected(RejectReason.NO_WALLET, service.mint(id("m1"), NEVER, coins(1), PAY));
        assertRejected(RejectReason.NO_WALLET, service.mint(id("m1"), NEVER, coins(1), PAY));
        assertEquals(Optional.empty(), await(service.findTransaction(id("m1"))));

        db.login(provisioning, NEVER);

        LedgerEntry first = applied(service.mint(id("m1"), NEVER, coins(1), PAY)).entry();
        assertEquals(new WalletResult.AlreadyApplied(first), await(service.mint(id("m1"), NEVER, coins(1), PAY)));
        assertEquals(Money.ofMinor(100), balance(NEVER));
        assertEquals(List.of("m1"), ledgerIds());
    }

    @Test
    void anIdAlreadyAppliedIsAnsweredBeforeTheWalletIsLookedUp() throws Exception {
        LedgerEntry first = applied(service.mint(id("m1"), A, coins(1), PAY)).entry();

        // The ledger decides first: the same ID for an account without a wallet is a conflict, not NO_WALLET.
        assertRejected(RejectReason.TRANSACTION_ID_CONFLICT, service.mint(id("m1"), NEVER, coins(1), PAY));
        assertEquals(new WalletResult.AlreadyApplied(first), await(service.mint(id("m1"), A, coins(1), PAY)));
    }

    @Test
    void aWalletFromAnEarlierLoginTakesPartWhileItsOwnerIsAway() throws Exception {
        // Nothing here logs in: the wallets stay usable for as long as they exist, across restarts too.
        applied(service.mint(id("m1"), A, coins(5), PAY));
        db = db.restart();
        service = new WalletService(db.database, provisioning, CLOCK);

        applied(service.transfer(id("t1"), A, B, coins(2), PAY));
        applied(service.sink(id("s1"), B, coins(1), PAY));

        assertEquals(Money.ofMinor(300), balance(A));
        assertEquals(Money.ofMinor(100), balance(B));
    }

    @Test
    void nullArgumentsFailWithoutDatabaseWork() {
        assertInstanceOf(NullPointerException.class, EconomyTestDatabase.rootFailure(service.mint(null, A, coins(1), PAY)));
        assertInstanceOf(NullPointerException.class, EconomyTestDatabase.rootFailure(service.mint(id("m"), null, coins(1), PAY)));
        assertInstanceOf(NullPointerException.class, EconomyTestDatabase.rootFailure(service.sink(id("s"), A, null, PAY)));
        assertInstanceOf(NullPointerException.class, EconomyTestDatabase.rootFailure(service.transfer(id("t"), A, B, coins(1), null)));
        assertInstanceOf(NullPointerException.class, EconomyTestDatabase.rootFailure(service.transfer(id("t"), null, B, coins(1), PAY)));
        assertInstanceOf(NullPointerException.class, EconomyTestDatabase.rootFailure(service.wallet(null)));
        assertInstanceOf(NullPointerException.class, EconomyTestDatabase.rootFailure(service.findTransaction(null)));
        assertInstanceOf(NullPointerException.class, EconomyTestDatabase.rootFailure(service.history(null, 1, 1)));
    }

    // --- reading ---

    @Test
    void walletDoesNotCreateAWallet() throws Exception {
        assertEquals(Optional.empty(), await(service.wallet(NEVER)));
        assertEquals(List.of("2"), db.queryStrings("SELECT count(*) FROM wallets"));
    }

    @Test
    void findTransactionAndHistory() throws Exception {
        LedgerEntry m1 = applied(service.mint(id("m1"), A, coins(5), PAY)).entry();
        applied(service.transfer(id("t1"), A, B, coins(1), PAY));
        applied(service.transfer(id("t2"), B, A, coins(1), PAY));

        assertEquals(Optional.of(m1), await(service.findTransaction(id("m1"))));
        assertEquals(Optional.empty(), await(service.findTransaction(id("none"))));

        List<LedgerEntry> page = await(service.history(A, Long.MAX_VALUE, 2));
        assertEquals(List.of("t2", "t1"), page.stream().map(e -> e.transactionId().value()).toList());
        List<LedgerEntry> next = await(service.history(A, page.getLast().entryId(), 2));
        assertEquals(List.of("m1"), next.stream().map(e -> e.transactionId().value()).toList());
    }

    @Test
    void invalidHistoryPagesFailWithoutDatabaseWork() {
        assertInstanceOf(IllegalArgumentException.class, EconomyTestDatabase.rootFailure(service.history(A, Long.MAX_VALUE, 0)));
        assertInstanceOf(IllegalArgumentException.class, EconomyTestDatabase.rootFailure(service.history(A, Long.MAX_VALUE, 101)));
        assertInstanceOf(IllegalArgumentException.class, EconomyTestDatabase.rootFailure(service.history(A, 0, 10)));
    }

    // --- helpers ---

    private void assertConsistent() throws Exception {
        assertEquals(0, db.walletsOutOfBalance(), "wallets out of balance with the ledger");
        assertEquals(0, db.supplyDifference(), "money supply differs from the ledger");
    }

    private static WalletResult.Applied applied(CompletableFuture<WalletResult> future) throws Exception {
        return assertInstanceOf(WalletResult.Applied.class, await(future));
    }

    private static void assertRejected(RejectReason reason, CompletableFuture<WalletResult> future) throws Exception {
        WalletResult.Rejected rejected = assertInstanceOf(WalletResult.Rejected.class, await(future));
        assertEquals(reason, rejected.reason(), rejected.detail());
        assertTrue(!rejected.detail().isBlank());
    }

    private void assertRefusedAndNothingChanged(RejectReason reason, Supplier<CompletableFuture<WalletResult>> request) throws Exception {
        List<String> before = allRows();

        assertRejected(reason, request.get());

        assertEquals(before, allRows());
    }

    // Wallets and ledger, every balance and timestamp. A wallet or a MINT made by mistake would show here.
    private List<String> allRows() throws Exception {
        List<String> rows = new ArrayList<>(db.queryStrings(
                "SELECT player_uuid || '|' || balance_minor || '|' || created_at || '|' || updated_at FROM wallets ORDER BY 1"));
        rows.addAll(ledgerIds());
        return rows;
    }

    private Money balance(UUID owner) throws Exception {
        return await(service.wallet(owner)).orElseThrow().balance();
    }

    private List<String> ledgerIds() throws Exception {
        return db.queryStrings("SELECT transaction_id FROM ledger_entries ORDER BY entry_id");
    }

    static TransactionId id(String value) {
        return TransactionId.of(value);
    }

    static Money coins(long coins) {
        return Money.ofMinor(coins * Money.MINOR_PER_COIN);
    }
}
