package com.ourserver.gamecore.terminal;

import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.Function;

/**
 * A placed terminal's changing state, kept in the barrel's PDC next to its {@link TerminalBlockData}
 * registration: whether its owner paused it, and its last sale (GDD 4.5). Plain data, so it can be
 * tested without a server. Every field is optional: a terminal placed before this existed reads as
 * running with no sale yet.
 *
 * @param paused         the owner stopped it selling
 * @param lastSaleMinor  what the last sale paid, in minor units
 * @param lastSaleAt     when it was paid, epoch milliseconds
 */
public record TerminalStatus(boolean paused, OptionalLong lastSaleMinor, OptionalLong lastSaleAt) {

    public static final String PAUSED = "terminal_paused";
    public static final String LAST_SALE_MINOR = "terminal_last_sale_minor";
    public static final String LAST_SALE_AT = "terminal_last_sale_at";

    /** Running, never sold. */
    public static final TerminalStatus NEW = new TerminalStatus(false, OptionalLong.empty(), OptionalLong.empty());

    public TerminalStatus {
        Objects.requireNonNull(lastSaleMinor, "lastSaleMinor");
        Objects.requireNonNull(lastSaleAt, "lastSaleAt");
        if (lastSaleMinor.isPresent() != lastSaleAt.isPresent()) {
            throw new IllegalArgumentException("A last sale needs both its amount and its time");
        }
    }

    public TerminalStatus withPaused(boolean paused) {
        return new TerminalStatus(paused, lastSaleMinor, lastSaleAt);
    }

    public TerminalStatus withSale(long minor, long at) {
        return new TerminalStatus(paused, OptionalLong.of(minor), OptionalLong.of(at));
    }

    /** The fields to store; a missing value is stored as no entry. */
    public Map<String, String> encode() {
        java.util.HashMap<String, String> fields = new java.util.HashMap<>();
        fields.put(PAUSED, paused ? "true" : null);
        fields.put(LAST_SALE_MINOR, lastSaleMinor.isPresent() ? Long.toString(lastSaleMinor.getAsLong()) : null);
        fields.put(LAST_SALE_AT, lastSaleAt.isPresent() ? Long.toString(lastSaleAt.getAsLong()) : null);
        return fields;
    }

    /** Reads stored fields back; anything unreadable counts as missing, so a bad value never stops a terminal. */
    public static TerminalStatus decode(Function<String, String> stored) {
        Objects.requireNonNull(stored, "stored");
        boolean paused = "true".equals(stored.apply(PAUSED));
        OptionalLong minor = number(stored.apply(LAST_SALE_MINOR));
        OptionalLong at = number(stored.apply(LAST_SALE_AT));
        if (minor.isPresent() != at.isPresent()) {
            return new TerminalStatus(paused, OptionalLong.empty(), OptionalLong.empty());
        }
        return new TerminalStatus(paused, minor, at);
    }

    private static OptionalLong number(String value) {
        if (value == null) {
            return OptionalLong.empty();
        }
        try {
            long number = Long.parseLong(value);
            return number < 0 ? OptionalLong.empty() : OptionalLong.of(number);
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
    }
}
