package com.ourserver.gamecore.economy;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The idempotency key of a wallet transaction. A caller makes one per business request and reuses
 * it when retrying that request, so the request changes balances at most once.
 *
 * <p>IDs starting with {@value #SYSTEM_PREFIX} are reserved for GameCore itself: {@link #of} refuses
 * them, so callers cannot create one. This is a class rather than a record so that no public
 * constructor can bypass that rule.
 */
public final class TransactionId {

    public static final int MAX_LENGTH = 64;

    static final String SYSTEM_PREFIX = "sys:";
    private static final String WALLET_INIT_PREFIX = SYSTEM_PREFIX + "wallet-init:";
    private static final Pattern FORMAT = Pattern.compile("[a-z0-9:._-]{1," + MAX_LENGTH + "}");

    private final String value;

    private TransactionId(String value) {
        this.value = value;
    }

    /**
     * A caller's transaction ID: 1 to {@value #MAX_LENGTH} characters from {@code a-z 0-9 : . _ -}.
     *
     * @throws IllegalArgumentException if the format is wrong or the ID starts with {@value #SYSTEM_PREFIX}
     */
    public static TransactionId of(String value) {
        Objects.requireNonNull(value, "value");
        if (!FORMAT.matcher(value).matches()) {
            throw new IllegalArgumentException("Transaction ID must be 1-" + MAX_LENGTH
                    + " characters from a-z 0-9 : . _ -, got \"" + value + "\"");
        }
        if (value.startsWith(SYSTEM_PREFIX)) {
            throw new IllegalArgumentException("Transaction IDs starting with \"" + SYSTEM_PREFIX
                    + "\" are reserved for GameCore, got \"" + value + "\"");
        }
        return new TransactionId(value);
    }

    /** A new random ID (a lowercase UUID), for a request that has no natural key of its own. */
    public static TransactionId random() {
        return new TransactionId(UUID.randomUUID().toString());
    }

    /** The system ID of the initial grant to {@code owner}'s wallet. */
    static TransactionId walletInit(UUID owner) {
        Objects.requireNonNull(owner, "owner");
        return new TransactionId(WALLET_INIT_PREFIX + owner);
    }

    /**
     * An ID read back from the ledger. Only the limits the database itself enforces are checked, so
     * rows written under other rules (system IDs, a future format) can still be read.
     *
     * @throws IllegalArgumentException if the value is empty or longer than {@value #MAX_LENGTH}
     */
    static TransactionId stored(String value) {
        Objects.requireNonNull(value, "value");
        if (value.isEmpty() || value.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Stored transaction ID has " + value.length() + " characters");
        }
        return new TransactionId(value);
    }

    /** Whether this is a GameCore system ID (starts with {@value #SYSTEM_PREFIX}). */
    public boolean isSystem() {
        return value.startsWith(SYSTEM_PREFIX);
    }

    public String value() {
        return value;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TransactionId id && value.equals(id.value);
    }

    @Override
    public int hashCode() {
        return value.hashCode();
    }

    @Override
    public String toString() {
        return value;
    }
}
