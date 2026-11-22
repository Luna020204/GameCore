package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.database.DatabaseManager;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Every server purchase goes through here (GC-204, GDD 3.2): manual {@code /sell} and the auto-sell
 * terminals alike. Amounts are raw items per resource; turning item stacks into raw items (a
 * condensed item is 576) is the caller's job, since this package knows nothing about items.
 *
 * <p>A sale is one {@code BEGIN IMMEDIATE} transaction: for each resource read V, price the quantity
 * with {@link PricingEngine}, then mint the total to the recipient and record the supply. Only one
 * such transaction runs at a time, so two sales of one resource never use the same V, and a payout
 * that fails records no supply.
 *
 * <p>This service only moves money. Taking the items away before a sale and giving them back after
 * a refusal is the caller's job, and is not atomic with the payout (see docs/market.md).
 */
public final class SellService {

    private final DatabaseManager database;
    private final WalletService wallets;
    private final MarketSupply supply;
    private final PricingEngine pricing;
    private final Clock clock;

    SellService(DatabaseManager database, WalletService wallets, MarketSupply supply, PricingEngine pricing, Clock clock) {
        this.database = Objects.requireNonNull(database, "database");
        this.wallets = Objects.requireNonNull(wallets, "wallets");
        this.supply = Objects.requireNonNull(supply, "supply");
        this.pricing = Objects.requireNonNull(pricing, "pricing");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Whether the server buys this resource at all (it has a configured price curve). */
    public boolean buys(MarketResource resource) {
        return pricing.buys(resource);
    }

    /**
     * What selling these raw quantities would pay now. Read-only: the market does not change.
     * Resources the server does not buy are listed in {@link SaleQuote#notBought()}.
     */
    public CompletableFuture<SaleQuote> quote(Map<MarketResource, Long> quantities) {
        Map<MarketResource, Long> wanted;
        try {
            wanted = positive(quantities);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        long now = clock.millis();
        return database.submit(connection -> {
            Map<MarketResource, Money> parts = new EnumMap<>(MarketResource.class);
            Set<MarketResource> notBought = EnumSet.noneOf(MarketResource.class);
            Money total = Money.ZERO;
            for (Map.Entry<MarketResource, Long> item : wanted.entrySet()) {
                if (!pricing.buys(item.getKey())) {
                    notBought.add(item.getKey());
                    continue;
                }
                Money part = price(connection, item.getKey(), item.getValue(), now);
                parts.put(item.getKey(), part);
                total = total.plus(part);
            }
            return new SaleQuote(total, parts, notBought);
        });
    }

    /**
     * Sells raw quantities and pays {@code recipient}. Retrying with the same transaction ID after an
     * unclear failure never pays twice: it answers {@link SaleResult.AlreadySold}.
     *
     * @param id        unique for each sale, for example one per command or per terminal cycle
     * @param recipient who is paid; needs a wallet like any other payout
     * @param reason    the ledger reason, for example {@code market.sell}
     */
    public CompletableFuture<SaleResult> sell(TransactionId id, UUID recipient, Map<MarketResource, Long> quantities,
                                              Reason reason) {
        Map<MarketResource, Long> wanted;
        try {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(recipient, "recipient");
            Objects.requireNonNull(reason, "reason");
            wanted = positive(quantities);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        if (wanted.isEmpty()) {
            return rejected(SaleRejection.NOTHING_TO_SELL, "No resource has a quantity above zero");
        }
        for (MarketResource resource : wanted.keySet()) {
            if (!pricing.buys(resource)) {
                return rejected(SaleRejection.NOT_BOUGHT, "The server does not buy " + resource.code());
            }
        }
        long now = clock.millis();
        return database.inTransaction(connection -> apply(connection, id, recipient, wanted, reason, now))
                .exceptionallyCompose(failure -> {
                    Throwable cause = unwrap(failure);
                    // Refusals roll the transaction back on purpose; anything else is a real failure.
                    if (cause instanceof Refused refused) {
                        return CompletableFuture.completedFuture(refused.result);
                    }
                    if (cause instanceof TransactionRejected rejected) {
                        WalletResult.Rejected wallet = rejected.toResult();
                        return CompletableFuture.completedFuture(new SaleResult.Rejected(SaleRejection.WALLET,
                                wallet.reason() + ": " + wallet.detail()));
                    }
                    return CompletableFuture.failedFuture(cause);
                });
    }

    private SaleResult apply(Connection connection, TransactionId id, UUID recipient, Map<MarketResource, Long> wanted,
                             Reason reason, long now) throws SQLException {
        var existing = wallets.findTransaction(connection, id);
        if (existing.isPresent()) {
            return new SaleResult.AlreadySold(existing.get());
        }
        Map<MarketResource, Money> parts = new EnumMap<>(MarketResource.class);
        Money total = Money.ZERO;
        try {
            for (Map.Entry<MarketResource, Long> item : wanted.entrySet()) {
                Money part = price(connection, item.getKey(), item.getValue(), now);
                parts.put(item.getKey(), part);
                total = total.plus(part);
            }
        } catch (IllegalArgumentException e) {
            throw new Refused(new SaleResult.Rejected(SaleRejection.TOO_LARGE, e.getMessage()));
        }
        if (total.isZero()) {
            throw new Refused(new SaleResult.Rejected(SaleRejection.TOO_SMALL, "The sale pays less than 1 minor unit"));
        }
        WalletResult paid = wallets.mintInTransaction(connection, id, recipient, total, reason, now);
        if (!(paid instanceof WalletResult.Applied applied)) {
            // The ID was checked as unused above, inside this transaction, so this cannot happen.
            throw new IllegalStateException("Payout of new sale " + id + " was answered " + paid);
        }
        for (Map.Entry<MarketResource, Long> item : wanted.entrySet()) {
            supply.record(connection, new MarketSale(id, item.getKey(), item.getValue(), now));
        }
        return new SaleResult.Sold(total, parts, applied.entry());
    }

    private Money price(Connection connection, MarketResource resource, long quantity, long now) throws SQLException {
        long volume = supply.volumeAt(connection, resource, now);
        return pricing.settle(resource, volume, quantity)
                .orElseThrow(() -> new IllegalStateException("The server does not buy " + resource.code()));
    }

    // The resources with a quantity above zero, in a stable order.
    private static Map<MarketResource, Long> positive(Map<MarketResource, Long> quantities) {
        Objects.requireNonNull(quantities, "quantities");
        Map<MarketResource, Long> result = new EnumMap<>(MarketResource.class);
        quantities.forEach((resource, quantity) -> {
            Objects.requireNonNull(resource, "resource");
            Objects.requireNonNull(quantity, "quantity");
            if (quantity < 0 || quantity > MarketSale.MAX_RAW_QUANTITY) {
                throw new IllegalArgumentException("Quantity of " + resource.code() + " must be 0-"
                        + MarketSale.MAX_RAW_QUANTITY + ", got " + quantity);
            }
            if (quantity > 0) {
                result.put(resource, quantity);
            }
        });
        return result;
    }

    private static CompletableFuture<SaleResult> rejected(SaleRejection reason, String detail) {
        return CompletableFuture.completedFuture(new SaleResult.Rejected(reason, detail));
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    // Rolls the sale's transaction back and carries the answer out of it.
    private static final class Refused extends RuntimeException {

        private final SaleResult.Rejected result;

        Refused(SaleResult.Rejected result) {
            super(result.detail(), null, false, false);
            this.result = result;
        }
    }
}
