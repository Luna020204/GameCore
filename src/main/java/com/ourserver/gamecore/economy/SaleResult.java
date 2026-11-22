package com.ourserver.gamecore.economy;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/** The outcome of {@link SellService#sell}. */
public sealed interface SaleResult permits SaleResult.Sold, SaleResult.AlreadySold, SaleResult.Rejected {

    /**
     * The sale was paid and its supply recorded, all in one transaction.
     *
     * @param total what the recipient was paid
     * @param parts what each resource paid; they add up to {@code total}
     * @param entry the payout's ledger entry
     */
    record Sold(Money total, Map<MarketResource, Money> parts, LedgerEntry entry) implements SaleResult {
        public Sold {
            Objects.requireNonNull(total, "total");
            Objects.requireNonNull(entry, "entry");
            parts = Collections.unmodifiableMap(new EnumMap<>(Objects.requireNonNull(parts, "parts")));
        }
    }

    /** This transaction ID was already paid earlier; nothing was paid or recorded again. */
    record AlreadySold(LedgerEntry entry) implements SaleResult {
        public AlreadySold {
            Objects.requireNonNull(entry, "entry");
        }
    }

    /** Nothing was paid or recorded. The items must be given back. */
    record Rejected(SaleRejection reason, String detail) implements SaleResult {
        public Rejected {
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(detail, "detail");
        }
    }
}
