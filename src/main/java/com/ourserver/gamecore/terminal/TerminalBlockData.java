package com.ourserver.gamecore.terminal;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * What a placed Auto-Sell Terminal stores in its barrel's PDC (GC-305), as plain data so it can
 * be tested without a server. {@link TerminalBlocks} reads and writes it on the block.
 *
 * <p>The barrel's own 27 slots are the terminal's stock; nothing about the stock is stored here.
 * Every value is stored as a string under the field names below, plus {@link #FORMAT} holding
 * {@link #FORMAT_VERSION}. A plain barrel has no {@link #FORMAT} field, so it can never pass as a
 * terminal. The field names are permanent: renaming one orphans every placed terminal.
 *
 * @param terminalId      unique for each placement; a terminal broken and placed again gets a new one
 * @param registeredOwner the player whose being online lets it sell (GC-306); initially the placer
 * @param payoutRecipient who is paid for its sales (GC-306); initially the placer
 * @param placedAt        epoch milliseconds
 */
public record TerminalBlockData(UUID terminalId, UUID registeredOwner, UUID payoutRecipient, long placedAt) {

    public static final String FORMAT = "terminal_format";
    public static final String TERMINAL_ID = "terminal_id";
    public static final String REGISTERED_OWNER = "registered_owner";
    public static final String PAYOUT_RECIPIENT = "payout_recipient";
    public static final String PLACED_AT = "placed_at";

    public static final int FORMAT_VERSION = 1;

    public TerminalBlockData {
        Objects.requireNonNull(terminalId, "terminalId");
        Objects.requireNonNull(registeredOwner, "registeredOwner");
        Objects.requireNonNull(payoutRecipient, "payoutRecipient");
        if (placedAt < 0) {
            throw new IllegalArgumentException("placedAt must be >= 0: " + placedAt);
        }
    }

    /** A newly placed terminal: a fresh ID, and the placer as both owner and recipient. */
    public static TerminalBlockData placedBy(UUID placer, long now) {
        Objects.requireNonNull(placer, "placer");
        return new TerminalBlockData(UUID.randomUUID(), placer, placer, now);
    }

    /** Changes whose presence enables sales, preserving the existing payout recipient. */
    public TerminalBlockData withRegisteredOwner(UUID owner) {
        return new TerminalBlockData(terminalId, owner, payoutRecipient, placedAt);
    }

    /** The same terminal paying someone else. */
    public TerminalBlockData withPayoutRecipient(UUID recipient) {
        return new TerminalBlockData(terminalId, registeredOwner, Objects.requireNonNull(recipient, "recipient"), placedAt);
    }

    /** The fields to store, by name. */
    public Map<String, String> encode() {
        return Map.of(
                FORMAT, Integer.toString(FORMAT_VERSION),
                TERMINAL_ID, terminalId.toString(),
                REGISTERED_OWNER, registeredOwner.toString(),
                PAYOUT_RECIPIENT, payoutRecipient.toString(),
                PLACED_AT, Long.toString(placedAt));
    }

    /**
     * Reads stored fields back.
     *
     * @param stored the stored string for a field name, or {@code null} when there is none
     */
    public static Decoded decode(Function<String, String> stored) {
        Objects.requireNonNull(stored, "stored");
        String format = stored.apply(FORMAT);
        if (format == null) {
            return new Decoded.NotTerminal();
        }
        if (!Integer.toString(FORMAT_VERSION).equals(format)) {
            return new Decoded.Corrupt("unknown format " + format);
        }
        try {
            return new Decoded.Terminal(new TerminalBlockData(
                    uuid(stored, TERMINAL_ID),
                    uuid(stored, REGISTERED_OWNER),
                    uuid(stored, PAYOUT_RECIPIENT),
                    Long.parseLong(required(stored, PLACED_AT))));
        } catch (IllegalArgumentException e) {
            return new Decoded.Corrupt(e.getMessage());
        }
    }

    private static UUID uuid(Function<String, String> stored, String field) {
        String value = required(stored, field);
        UUID id = UUID.fromString(value);
        // UUID.fromString accepts short forms such as "1-2-3-4-5"; only the canonical form is ours.
        if (!id.toString().equals(value)) {
            throw new IllegalArgumentException(field + " is not a canonical UUID: " + value);
        }
        return id;
    }

    private static String required(Function<String, String> stored, String field) {
        String value = stored.apply(field);
        if (value == null) {
            throw new IllegalArgumentException("missing " + field);
        }
        return value;
    }

    /** The result of {@link #decode}. */
    public sealed interface Decoded {

        /** Whether the block is a terminal, readable or not. Corrupt ones are still protected. */
        default boolean isTerminal() {
            return !(this instanceof NotTerminal);
        }

        /** No terminal data: a plain barrel. */
        record NotTerminal() implements Decoded {
        }

        /** A readable terminal. */
        record Terminal(TerminalBlockData data) implements Decoded {
            public Terminal {
                Objects.requireNonNull(data, "data");
            }
        }

        /** Marked as a terminal, but the other fields cannot be read. */
        record Corrupt(String reason) implements Decoded {
            public Corrupt {
                Objects.requireNonNull(reason, "reason");
            }
        }
    }
}
