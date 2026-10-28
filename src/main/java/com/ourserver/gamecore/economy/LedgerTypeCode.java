package com.ourserver.gamecore.economy;

import java.util.Objects;
import java.util.Optional;

/**
 * The type code of a ledger entry as stored, kept even when this version of GameCore does not know
 * the type, so entries written by a later migration can still be read, listed and audited.
 *
 * @param code the stored code, 1 to {@value #MAX_LENGTH} characters
 */
public record LedgerTypeCode(String code) {

    public static final int MAX_LENGTH = 32;

    public LedgerTypeCode {
        Objects.requireNonNull(code, "code");
        if (code.isEmpty() || code.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Ledger type code has " + code.length() + " characters, expected 1-"
                    + MAX_LENGTH);
        }
    }

    public static LedgerTypeCode of(LedgerEntryType type) {
        return new LedgerTypeCode(Objects.requireNonNull(type, "type").code());
    }

    /** The type if this version knows it, otherwise empty. */
    public Optional<LedgerEntryType> known() {
        return LedgerEntryType.fromCode(code);
    }
}
