package com.ourserver.gamecore.economy;

import java.util.Objects;

/**
 * One resource of one completed server purchase, as recorded for the 24-hour supply (GC-202).
 *
 * @param transactionId the sale's ledger entry; it must already be written in the same transaction
 * @param resource      what the server bought
 * @param rawQuantity   how many raw items, with condensed items already counted as raw
 * @param soldAt        when the sale completed, UTC epoch milliseconds
 */
public record MarketSale(TransactionId transactionId, MarketResource resource, long rawQuantity, long soldAt) {

    /** Largest raw quantity one sale may record; the database checks the same limit. */
    public static final long MAX_RAW_QUANTITY = 1_000_000_000_000L;

    public MarketSale {
        Objects.requireNonNull(transactionId, "transactionId");
        Objects.requireNonNull(resource, "resource");
        if (rawQuantity < 1 || rawQuantity > MAX_RAW_QUANTITY) {
            throw new IllegalArgumentException("Raw quantity must be 1-" + MAX_RAW_QUANTITY + ", got " + rawQuantity);
        }
        if (soldAt < 0) {
            throw new IllegalArgumentException("soldAt must be >= 0, got " + soldAt);
        }
    }
}
