package com.ourserver.gamecore.economy;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Why a transaction happened, as a fixed machine code such as {@code claim.purchase}: lowercase
 * words separated by dots, at most {@value #MAX_LENGTH} characters. It is part of the request that a
 * retry with the same transaction ID must repeat exactly, so it must never be player-facing or
 * translated text.
 *
 * <p>A class rather than a record so the relaxed read path below stays package-private.
 */
public final class Reason {

    public static final int MAX_LENGTH = 64;

    private static final Pattern FORMAT = Pattern.compile("[a-z0-9_]+(\\.[a-z0-9_]+)+");

    /** The reason of every initial wallet grant. */
    static final Reason WALLET_INITIAL = new Reason("wallet.initial");

    private final String code;

    private Reason(String code) {
        this.code = code;
    }

    /**
     * @throws IllegalArgumentException unless the code is dot-separated words of {@code a-z 0-9 _}
     *     with at least one dot, and at most {@value #MAX_LENGTH} characters
     */
    public static Reason of(String code) {
        Objects.requireNonNull(code, "code");
        if (code.length() > MAX_LENGTH || !FORMAT.matcher(code).matches()) {
            throw new IllegalArgumentException("Reason must be a code like \"module.reason\" of at most "
                    + MAX_LENGTH + " characters, got \"" + code + "\"");
        }
        return new Reason(code);
    }

    /**
     * A reason read back from the ledger. Only the database's own limits are checked, so rows
     * written under other rules can still be read.
     *
     * @throws IllegalArgumentException if the code is empty or longer than {@value #MAX_LENGTH}
     */
    static Reason stored(String code) {
        Objects.requireNonNull(code, "code");
        if (code.isEmpty() || code.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Stored reason has " + code.length() + " characters");
        }
        return new Reason(code);
    }

    public String code() {
        return code;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Reason reason && code.equals(reason.code);
    }

    @Override
    public int hashCode() {
        return code.hashCode();
    }

    @Override
    public String toString() {
        return code;
    }
}
