package com.ourserver.gamecore.economy;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * A ledger entry about to be written. It takes a {@link LedgerEntryType}, never a free code, and is
 * package-private: the wallet service and the provisioner behind it are the only writers, so they
 * can only write the types this version supports.
 *
 * @param transactionId    the transaction's ID
 * @param type             a supported type; the sides must match it
 * @param from             the paying wallet, if the type has one
 * @param to               the receiving wallet, if the type has one
 * @param amount           at least 1 minor unit
 * @param reason           the reason code
 * @param fromBalanceAfter the payer's balance after the entry, present exactly when {@code from} is
 * @param toBalanceAfter   the receiver's balance after the entry, present exactly when {@code to} is
 * @param createdAt        UTC epoch milliseconds
 */
record NewLedgerEntry(TransactionId transactionId, LedgerEntryType type, Optional<UUID> from, Optional<UUID> to,
                      Money amount, Reason reason, OptionalLong fromBalanceAfter, OptionalLong toBalanceAfter,
                      long createdAt) {

    NewLedgerEntry {
        Objects.requireNonNull(transactionId, "transactionId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(reason, "reason");
        LedgerEntry.checkSides(from, to, amount, fromBalanceAfter, toBalanceAfter);
        LedgerEntry.checkShape(type, from, to);
    }
}
