package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.SqlWork;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Changes and reads wallet balances. Every balance change is one database transaction that
 * updates the wallets and writes one ledger entry together, or changes nothing.
 *
 * <p>Transactions use wallets that already exist, online or offline, and never create one: a wallet
 * and its initial grant come only from a login.
 *
 * <p>Results and failures:
 * <ul>
 *   <li>{@link WalletResult.Applied}: this call changed the balances.</li>
 *   <li>{@link WalletResult.AlreadyApplied}: an earlier request with the same transaction ID and
 *       the same type, wallets, amount and reason did it; nothing changed now.</li>
 *   <li>{@link WalletResult.Rejected}: a well-formed request that cannot be done; nothing changed,
 *       and the transaction ID stays unused, so the same request can succeed later.</li>
 *   <li>A failed future: a null argument ({@link NullPointerException}, nothing queued), or a
 *       database failure. A database failure does not prove nothing was applied: look the
 *       transaction ID up with {@link #findTransaction}, or repeat the same request with the same
 *       ID, which is applied at most once.</li>
 * </ul>
 *
 * <p>Every method returns at once and completes its future on the database thread. Nothing here
 * calls the Paper API; callers switch to the main thread before changing game state. Cancelling a
 * returned future only stops waiting: the database work still runs.
 */
public final class WalletService {

    private final DatabaseManager database;
    private final WalletProvisioning provisioning;
    private final WalletRepository wallets;
    private final LedgerRepository ledger;
    private final Clock clock;

    WalletService(DatabaseManager database, WalletProvisioning provisioning, Clock clock) {
        this(database, provisioning, new SqliteWalletRepository(), new SqliteLedgerRepository(), clock);
    }

    WalletService(DatabaseManager database, WalletProvisioning provisioning, WalletRepository wallets,
                  LedgerRepository ledger, Clock clock) {
        this.database = Objects.requireNonNull(database, "database");
        this.provisioning = Objects.requireNonNull(provisioning, "provisioning");
        this.wallets = Objects.requireNonNull(wallets, "wallets");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** The wallet of {@code owner}, or empty if none exists yet. Never creates one. */
    public CompletableFuture<Optional<Wallet>> wallet(UUID owner) {
        if (owner == null) {
            return CompletableFuture.failedFuture(new NullPointerException("owner"));
        }
        return database.submit(connection -> wallets.find(connection, owner));
    }

    /** The server creates {@code amount} and pays it to {@code to}. */
    public CompletableFuture<WalletResult> mint(TransactionId id, UUID to, Money amount, Reason reason) {
        if (to == null) {
            return CompletableFuture.failedFuture(new NullPointerException("to"));
        }
        return start(id, LedgerEntryType.MINT, Optional.empty(), Optional.of(to), amount, reason);
    }

    /** {@code amount} leaves {@code from} and the economy, for example a claim payment. */
    public CompletableFuture<WalletResult> sink(TransactionId id, UUID from, Money amount, Reason reason) {
        if (from == null) {
            return CompletableFuture.failedFuture(new NullPointerException("from"));
        }
        return start(id, LedgerEntryType.SINK, Optional.of(from), Optional.empty(), amount, reason);
    }

    /** {@code from} pays {@code amount} to {@code to}; both balances change in one transaction. */
    public CompletableFuture<WalletResult> transfer(TransactionId id, UUID from, UUID to, Money amount, Reason reason) {
        if (from == null || to == null) {
            return CompletableFuture.failedFuture(new NullPointerException(from == null ? "from" : "to"));
        }
        return start(id, LedgerEntryType.TRANSFER, Optional.of(from), Optional.of(to), amount, reason);
    }

    /** The ledger entry written for {@code id}, or empty if that transaction was never applied. */
    public CompletableFuture<Optional<LedgerEntry>> findTransaction(TransactionId id) {
        if (id == null) {
            return CompletableFuture.failedFuture(new NullPointerException("id"));
        }
        return database.submit(connection -> ledger.findByTransactionId(connection, id));
    }

    /**
     * Entries where {@code owner} pays or receives, newest first, with an entry ID below
     * {@code beforeEntryId}. Pass {@link Long#MAX_VALUE} for the first page and the last entry's ID
     * for the next.
     *
     * @param limit 1 to 100; anything else fails the future with {@link IllegalArgumentException}
     */
    public CompletableFuture<List<LedgerEntry>> history(UUID owner, long beforeEntryId, int limit) {
        if (owner == null) {
            return CompletableFuture.failedFuture(new NullPointerException("owner"));
        }
        if (limit < 1 || limit > SqliteLedgerRepository.MAX_HISTORY_PAGE || beforeEntryId <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("History needs a limit of 1-"
                    + SqliteLedgerRepository.MAX_HISTORY_PAGE + " and a positive beforeEntryId, got limit " + limit
                    + ", beforeEntryId " + beforeEntryId));
        }
        return database.submit(connection -> ledger.history(connection, owner, beforeEntryId, limit));
    }

    /**
     * Charges {@code from} (a SINK, money leaves the economy) and runs another module's database
     * work in the same transaction, so a purchase and what it buys are written together or not at
     * all (GC-104: a claim and its fee, GDD 2.4).
     *
     * <ul>
     *   <li>{@code work} runs first, on the database thread. If it throws, nothing is charged and the
     *       future fails with that exception (a module refusing its own request this way rolls back
     *       cleanly).</li>
     *   <li>Then the charge, under the same rules as {@link #sink}. If the wallet refuses it
     *       (insufficient funds, no wallet, ...) everything {@code work} wrote is rolled back too, and
     *       the result is {@link PaidWork.Refused}.</li>
     *   <li>A transaction ID that was used before is refused with
     *       {@link RejectReason#TRANSACTION_ID_CONFLICT}: the work it paid for cannot be repeated.</li>
     * </ul>
     */
    public <T> CompletableFuture<PaidWork<T>> sinkWith(TransactionId id, UUID from, Money amount, Reason reason,
                                                      SqlWork<T> work) {
        if (id == null || from == null || amount == null || reason == null || work == null) {
            return CompletableFuture.failedFuture(new NullPointerException("sinkWith arguments must not be null"));
        }
        if (amount.isZero()) {
            return CompletableFuture.completedFuture(new PaidWork.Refused<>(
                    new WalletResult.Rejected(RejectReason.INVALID_AMOUNT, "Transactions move at least 1 minor unit")));
        }
        long now = clock.millis();
        return database.inTransaction(connection -> {
            if (ledger.findByTransactionId(connection, id).isPresent()) {
                throw new TransactionRejected(RejectReason.TRANSACTION_ID_CONFLICT,
                        "Transaction ID " + id + " was already used");
            }
            T value = work.run(connection);
            WalletResult charged = apply(connection, new Request(id, LedgerEntryType.SINK, Optional.of(from),
                    Optional.empty(), amount, reason, now));
            if (!(charged instanceof WalletResult.Applied applied)) {
                throw new IllegalStateException("New charge " + id + " was answered " + charged);
            }
            return (PaidWork<T>) new PaidWork.Paid<>(value, applied.entry());
        }).exceptionallyCompose(failure -> {
            Throwable cause = unwrap(failure);
            return cause instanceof TransactionRejected rejected
                    ? CompletableFuture.completedFuture(new PaidWork.Refused<>(rejected.toResult()))
                    : CompletableFuture.failedFuture(cause);
        });
    }

    /**
     * Pays another player for something and runs that module's database work in the same
     * transaction (the player market): {@code from} pays {@code amount}, {@code to} receives
     * {@code amount - fee} (a TRANSFER) and {@code fee} leaves the economy (a SINK under
     * {@code id + ":fee"}). Like {@link #sinkWith}, {@code work} runs first and a refusal of either
     * payment rolls everything back.
     */
    public <T> CompletableFuture<PaidWork<T>> payWith(TransactionId id, UUID from, UUID to, Money amount, Money fee,
                                                     Reason reason, Reason feeReason, SqlWork<T> work) {
        if (id == null || from == null || to == null || amount == null || fee == null || reason == null
                || feeReason == null || work == null) {
            return CompletableFuture.failedFuture(new NullPointerException("payWith arguments must not be null"));
        }
        if (fee.minor() >= amount.minor()) {
            return CompletableFuture.completedFuture(new PaidWork.Refused<>(
                    new WalletResult.Rejected(RejectReason.INVALID_AMOUNT, "The fee must be less than the amount")));
        }
        TransactionId feeId = TransactionId.of(id.value() + ":fee");
        long now = clock.millis();
        return database.inTransaction(connection -> {
            if (ledger.findByTransactionId(connection, id).isPresent()) {
                throw new TransactionRejected(RejectReason.TRANSACTION_ID_CONFLICT,
                        "Transaction ID " + id + " was already used");
            }
            T value = work.run(connection);
            WalletResult paid = apply(connection, new Request(id, LedgerEntryType.TRANSFER, Optional.of(from),
                    Optional.of(to), amount.minus(fee), reason, now));
            if (!(paid instanceof WalletResult.Applied applied)) {
                throw new IllegalStateException("New payment " + id + " was answered " + paid);
            }
            if (!fee.isZero()) {
                WalletResult charged = apply(connection, new Request(feeId, LedgerEntryType.SINK, Optional.of(from),
                        Optional.empty(), fee, feeReason, now));
                if (!(charged instanceof WalletResult.Applied)) {
                    throw new IllegalStateException("New fee " + feeId + " was answered " + charged);
                }
            }
            return (PaidWork<T>) new PaidWork.Paid<>(value, applied.entry());
        }).exceptionallyCompose(failure -> {
            Throwable cause = unwrap(failure);
            return cause instanceof TransactionRejected rejected
                    ? CompletableFuture.completedFuture(new PaidWork.Refused<>(rejected.toResult()))
                    : CompletableFuture.failedFuture(cause);
        });
    }

    /**
     * Mints inside a caller's transaction, for services that must pay and write something else
     * atomically (the sell service, GC-204). Same rules as {@link #mint}, except that a zero amount
     * is the caller's to refuse. A refusal throws {@link TransactionRejected}, so the caller's
     * transaction rolls back.
     */
    WalletResult mintInTransaction(Connection connection, TransactionId id, UUID to, Money amount, Reason reason,
                                   long now) throws SQLException {
        return apply(connection, new Request(id, LedgerEntryType.MINT, Optional.empty(), Optional.of(to), amount,
                reason, now));
    }

    /** The ledger entry of a transaction ID, read inside a caller's transaction. */
    Optional<LedgerEntry> findTransaction(Connection connection, TransactionId id) throws SQLException {
        return ledger.findByTransactionId(connection, id);
    }

    // Requests that are refused whatever the database holds are answered here, without database work.
    private CompletableFuture<WalletResult> start(TransactionId id, LedgerEntryType type, Optional<UUID> from,
                                                  Optional<UUID> to, Money amount, Reason reason) {
        if (id == null || amount == null || reason == null) {
            return CompletableFuture.failedFuture(new NullPointerException(id == null ? "id" : amount == null ? "amount" : "reason"));
        }
        if (amount.isZero()) {
            return CompletableFuture.completedFuture(
                    new WalletResult.Rejected(RejectReason.INVALID_AMOUNT, "Transactions move at least 1 minor unit"));
        }
        if (from.isPresent() && from.equals(to)) {
            return CompletableFuture.completedFuture(
                    new WalletResult.Rejected(RejectReason.SAME_ACCOUNT, "Cannot transfer from a wallet to itself"));
        }
        Request request = new Request(id, type, from, to, amount, reason, clock.millis());
        return database.inTransaction(connection -> apply(connection, request))
                .exceptionallyCompose(failure -> {
                    Throwable cause = unwrap(failure);
                    // A refusal rolled the transaction back on purpose; anything else is a real failure.
                    return cause instanceof TransactionRejected rejected
                            ? CompletableFuture.completedFuture(rejected.toResult())
                            : CompletableFuture.failedFuture(cause);
                });
    }

    /**
     * The transaction itself. A refusal throws {@link TransactionRejected} so the database rolls
     * everything back. The wallets are read before anything is written, payer first.
     */
    private WalletResult apply(Connection connection, Request request) throws SQLException {
        Optional<LedgerEntry> existing = ledger.findByTransactionId(connection, request.id());
        if (existing.isPresent()) {
            if (request.sameAs(existing.get())) {
                return new WalletResult.AlreadyApplied(existing.get());
            }
            throw new TransactionRejected(RejectReason.TRANSACTION_ID_CONFLICT, "Transaction ID " + request.id()
                    + " was already used for a different request (entry " + existing.get().entryId() + ")");
        }

        Optional<Wallet> payer = request.from().isPresent()
                ? Optional.of(existingWallet(connection, request.from().get())) : Optional.empty();
        Optional<Wallet> receiver = request.to().isPresent()
                ? Optional.of(existingWallet(connection, request.to().get())) : Optional.empty();

        long amount = request.amount().minor();
        // Both limits are checked before anything is written, so a refusal is decided here and the
        // conditional updates below can only fail if something broke.
        if (payer.isPresent() && payer.get().balance().minor() < amount) {
            throw new TransactionRejected(RejectReason.INSUFFICIENT_FUNDS, "Wallet " + payer.get().owner()
                    + " holds " + payer.get().balance().minor() + " minor, " + amount + " needed");
        }
        if (receiver.isPresent() && receiver.get().balance().minor() > Money.MAX_MINOR - amount) {
            throw new TransactionRejected(RejectReason.BALANCE_LIMIT, "Wallet " + receiver.get().owner()
                    + " would go above " + Money.MAX_MINOR + " minor");
        }

        OptionalLong payerAfter = OptionalLong.empty();
        OptionalLong receiverAfter = OptionalLong.empty();
        if (payer.isPresent()) {
            if (!wallets.debit(connection, payer.get().owner(), request.amount(), request.now())) {
                throw new IllegalStateException("Debit of checked wallet " + payer.get().owner() + " changed nothing");
            }
            payerAfter = OptionalLong.of(payer.get().balance().minor() - amount);
        }
        if (receiver.isPresent()) {
            if (!wallets.credit(connection, receiver.get().owner(), request.amount(), request.now())) {
                // The debit above is undone with the rest of the transaction.
                throw new IllegalStateException("Credit of checked wallet " + receiver.get().owner() + " changed nothing");
            }
            receiverAfter = OptionalLong.of(receiver.get().balance().minor() + amount);
        }

        LedgerEntry entry = ledger.insert(connection, new NewLedgerEntry(request.id(), request.type(), request.from(),
                request.to(), request.amount(), request.reason(), payerAfter, receiverAfter, request.now()));
        return new WalletResult.Applied(entry);
    }

    private Wallet existingWallet(Connection connection, UUID owner) throws SQLException {
        return switch (provisioning.findWallet(connection, owner)) {
            case WalletProvisioning.Lookup.Found found -> found.wallet();
            case WalletProvisioning.Lookup.NoWallet none ->
                    throw new TransactionRejected(RejectReason.NO_WALLET, "Player " + owner + " has no wallet until their next login");
            case WalletProvisioning.Lookup.UnknownPlayer unknown ->
                    throw new TransactionRejected(RejectReason.UNKNOWN_PLAYER, "No player account has UUID " + owner);
        };
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    // One balance change as requested. The time is taken when the service is called.
    private record Request(TransactionId id, LedgerEntryType type, Optional<UUID> from, Optional<UUID> to,
                           Money amount, Reason reason, long now) {

        // Same type, wallets, amount and reason: a repeat of the request that wrote the entry.
        boolean sameAs(LedgerEntry entry) {
            return entry.type().code().equals(type.code()) && entry.from().equals(from) && entry.to().equals(to)
                    && entry.amount().equals(amount) && entry.reason().equals(reason);
        }
    }
}
