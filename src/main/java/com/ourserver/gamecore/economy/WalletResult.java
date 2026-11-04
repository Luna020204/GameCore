package com.ourserver.gamecore.economy;

import java.util.Objects;

/**
 * The outcome of a wallet transaction that reached the database: applied now, applied by an earlier
 * request with the same transaction ID, or turned down with nothing changed.
 *
 * <p>Database failures are not results: the returned future fails instead, and a failure does not
 * prove nothing was applied. Check with the same transaction ID before treating it as not done.
 */
public sealed interface WalletResult permits WalletResult.Applied, WalletResult.AlreadyApplied, WalletResult.Rejected {

    /** Whether the request's change is in the ledger, now or from before. */
    boolean applied();

    /** This request changed the balances; {@code entry} is the new ledger entry. */
    record Applied(LedgerEntry entry) implements WalletResult {

        public Applied {
            Objects.requireNonNull(entry, "entry");
        }

        @Override
        public boolean applied() {
            return true;
        }
    }

    /** An earlier request with the same transaction ID and the same content already did it; nothing changed now. */
    record AlreadyApplied(LedgerEntry entry) implements WalletResult {

        public AlreadyApplied {
            Objects.requireNonNull(entry, "entry");
        }

        @Override
        public boolean applied() {
            return true;
        }
    }

    /**
     * Turned down; nothing changed.
     *
     * @param reason why, for code
     * @param detail an English message for logs and diagnosis, never shown to players as is
     */
    record Rejected(RejectReason reason, String detail) implements WalletResult {

        public Rejected {
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(detail, "detail");
        }

        @Override
        public boolean applied() {
            return false;
        }
    }
}
