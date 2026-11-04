package com.ourserver.gamecore.economy;

import java.util.Objects;
import java.util.Optional;

/**
 * The ledger entry types this version of GameCore writes. The wallet service only ever writes these,
 * so adding a row to the database's type table alone does not make a new type usable: it also needs
 * a constant here and a service method, reviewed together with the audit rules.
 *
 * <p>Each type fixes which sides an entry has. The money always leaves {@code from} and arrives at
 * {@code to}; a missing side means money is created (no {@code from}) or removed (no {@code to}).
 */
public enum LedgerEntryType {

    /** The server creates money: only a receiver. */
    MINT(false, true),
    /** Money leaves the economy, for example a claim payment: only a payer. */
    SINK(true, false),
    /** Money moves between two different players. */
    TRANSFER(true, true);

    private final boolean hasFrom;
    private final boolean hasTo;

    LedgerEntryType(boolean hasFrom, boolean hasTo) {
        this.hasFrom = hasFrom;
        this.hasTo = hasTo;
    }

    /** Whether an entry of this type has a paying wallet. */
    public boolean hasFrom() {
        return hasFrom;
    }

    /** Whether an entry of this type has a receiving wallet. */
    public boolean hasTo() {
        return hasTo;
    }

    /** The code stored in the database, which is the constant's name. */
    public String code() {
        return name();
    }

    /** The type with this exact database code, or empty for a type this version does not know. */
    public static Optional<LedgerEntryType> fromCode(String code) {
        Objects.requireNonNull(code, "code");
        for (LedgerEntryType type : values()) {
            if (type.name().equals(code)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }
}
