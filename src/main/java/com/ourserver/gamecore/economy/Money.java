package com.ourserver.gamecore.economy;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An amount of game money in minor units (1 coin = {@value #MINOR_PER_COIN} minor). Never negative
 * and never above {@value #MAX_MINOR}. Zero is allowed so a balance can be empty; whether zero is a
 * valid amount for a transaction is decided by the wallet service, not here.
 *
 * <p>No {@code float} or {@code double} is used anywhere: amounts are whole minor units.
 *
 * @param minor the amount in minor units, 0 to {@value #MAX_MINOR}
 */
public record Money(long minor) implements Comparable<Money> {

    /** Minor units in one coin: amounts have two decimal places. */
    public static final long MINOR_PER_COIN = 100;

    /** Largest amount or balance, in minor units (10^15, that is 10^13 coins). */
    public static final long MAX_MINOR = 1_000_000_000_000_000L;

    public static final Money ZERO = new Money(0);

    // Whole coins with up to two decimals, ASCII digits only: no sign, spaces, grouping or exponent.
    // 14 integer digits are enough for the limit and cannot overflow a long once scaled.
    private static final Pattern DECIMAL = Pattern.compile("(\\d{1,14})(?:\\.(\\d{1,2}))?");

    /** @throws IllegalArgumentException if {@code minor} is negative or above {@value #MAX_MINOR} */
    public Money {
        if (minor < 0 || minor > MAX_MINOR) {
            throw new IllegalArgumentException("Amount " + minor + " minor is outside 0.." + MAX_MINOR);
        }
    }

    /** @throws IllegalArgumentException if {@code minor} is negative or above {@value #MAX_MINOR} */
    public static Money ofMinor(long minor) {
        return minor == 0 ? ZERO : new Money(minor);
    }

    /**
     * Reads an amount of coins such as {@code "12"}, {@code "12.5"} or {@code "12.34"}. More than two
     * decimal places is refused rather than rounded.
     *
     * @throws IllegalArgumentException if the text is not such an amount or is above the limit. The
     *     message is for logs, not for players
     */
    public static Money parse(String text) {
        Objects.requireNonNull(text, "text");
        Matcher matcher = DECIMAL.matcher(text);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Not an amount of coins with at most two decimal places: \"" + text + "\"");
        }
        long coins = Long.parseLong(matcher.group(1));
        String fraction = matcher.group(2);
        long cents = fraction == null ? 0 : Long.parseLong(fraction.length() == 1 ? fraction + "0" : fraction);
        long minor = Math.addExact(Math.multiplyExact(coins, MINOR_PER_COIN), cents);
        if (minor > MAX_MINOR) {
            throw new IllegalArgumentException("Amount \"" + text + "\" is above the limit of " + MAX_MINOR + " minor");
        }
        return ofMinor(minor);
    }

    /** Coins with exactly two decimal places, for example {@code "12.34"} or {@code "0.05"}. */
    public String format() {
        long cents = minor % MINOR_PER_COIN;
        return (minor / MINOR_PER_COIN) + "." + (cents < 10 ? "0" : "") + cents;
    }

    public boolean isZero() {
        return minor == 0;
    }

    /** @throws IllegalArgumentException if the sum is above {@value #MAX_MINOR} */
    public Money plus(Money other) {
        Objects.requireNonNull(other, "other");
        return ofMinor(Math.addExact(minor, other.minor));
    }

    /** @throws IllegalArgumentException if {@code other} is larger than this amount */
    public Money minus(Money other) {
        Objects.requireNonNull(other, "other");
        return ofMinor(Math.subtractExact(minor, other.minor));
    }

    @Override
    public int compareTo(Money other) {
        return Long.compare(minor, other.minor);
    }
}
