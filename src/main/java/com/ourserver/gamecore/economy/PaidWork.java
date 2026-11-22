package com.ourserver.gamecore.economy;

import java.util.Objects;

/** The outcome of {@link WalletService#sinkWith}: the work was paid for, or the wallet refused and nothing happened. */
public sealed interface PaidWork<T> permits PaidWork.Paid, PaidWork.Refused {

    /** The work and its charge were committed together. */
    record Paid<T>(T value, LedgerEntry entry) implements PaidWork<T> {
        public Paid {
            Objects.requireNonNull(entry, "entry");
        }
    }

    /** The wallet refused the charge; the work was rolled back as well. */
    record Refused<T>(WalletResult.Rejected rejection) implements PaidWork<T> {
        public Refused {
            Objects.requireNonNull(rejection, "rejection");
        }
    }
}
