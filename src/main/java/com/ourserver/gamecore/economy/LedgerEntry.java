package com.ourserver.gamecore.economy;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * One row of the ledger as read back: a completed change of balances. Rows are never changed or
 * deleted.
 *
 * <p>The amount leaves {@code from} and arrives at {@code to}. For a type this version knows, the
 * sides must match it; an unknown type keeps its stored code and only the general rules are checked,
 * so later entry types can still be read.
 *
 * @param entryId          the ledger's own row number, in the order entries were written
 * @param transactionId    the transaction's ID, unique in the ledger
 * @param type             the stored type code
 * @param from             the paying wallet, if the type has one
 * @param to               the receiving wallet, if the type has one
 * @param amount           the amount moved, at least 1 minor unit
 * @param reason           the reason code
 * @param fromBalanceAfter the payer's balance right after this entry, present exactly when {@code from} is
 * @param toBalanceAfter   the receiver's balance right after this entry, present exactly when {@code to} is
 * @param createdAt        when the entry was written, UTC epoch milliseconds
 */
public record LedgerEntry(long entryId, TransactionId transactionId, LedgerTypeCode type, Optional<UUID> from,
                          Optional<UUID> to, Money amount, Reason reason, OptionalLong fromBalanceAfter,
                          OptionalLong toBalanceAfter, long createdAt) {

    public LedgerEntry {
        if (entryId <= 0) {
            throw new IllegalArgumentException("entryId must be positive, got " + entryId);
        }
        Objects.requireNonNull(transactionId, "transactionId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(reason, "reason");
        checkSides(from, to, amount, fromBalanceAfter, toBalanceAfter);
        Optional<LedgerEntryType> known = type.known();
        if (known.isPresent()) {
            checkShape(known.get(), from, to);
        }
    }

    // Rules every entry follows whatever its type; the database enforces the same ones.
    static void checkSides(Optional<UUID> from, Optional<UUID> to, Money amount, OptionalLong fromBalanceAfter,
                           OptionalLong toBalanceAfter) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(fromBalanceAfter, "fromBalanceAfter");
        Objects.requireNonNull(toBalanceAfter, "toBalanceAfter");
        if (amount.isZero()) {
            throw new IllegalArgumentException("A ledger entry moves at least 1 minor unit");
        }
        if (from.isEmpty() && to.isEmpty()) {
            throw new IllegalArgumentException("A ledger entry needs a payer, a receiver or both");
        }
        if (from.isPresent() && from.equals(to)) {
            throw new IllegalArgumentException("A ledger entry cannot move money from a wallet to itself");
        }
        if (from.isPresent() != fromBalanceAfter.isPresent()) {
            throw new IllegalArgumentException("fromBalanceAfter must be present exactly when from is");
        }
        if (to.isPresent() != toBalanceAfter.isPresent()) {
            throw new IllegalArgumentException("toBalanceAfter must be present exactly when to is");
        }
        fromBalanceAfter.ifPresent(Money::ofMinor);
        toBalanceAfter.ifPresent(Money::ofMinor);
    }

    static void checkShape(LedgerEntryType type, Optional<UUID> from, Optional<UUID> to) {
        if (from.isPresent() != type.hasFrom() || to.isPresent() != type.hasTo()) {
            throw new IllegalArgumentException(type + " entries " + (type.hasFrom() ? "need" : "cannot have")
                    + " a payer and " + (type.hasTo() ? "need" : "cannot have") + " a receiver");
        }
    }
}
