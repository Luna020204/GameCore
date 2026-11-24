package com.ourserver.gamecore.economy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An amount of game money, dollars, in minor units ($1 = {@value #MINOR_PER_COIN} minor). Players see
 * it through {@link #display()}. The "coin" in some names is the old word for the same unit. Never negative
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

    /**
     * Whole units with exactly two decimal places and no symbol or grouping, for example {@code "1250.00"}
     * or {@code "0.05"}: the form {@link #parse} reads back, for logs and typed amounts. Players see
     * {@link #display()}.
     */
    public String format() {
        long cents = minor % MINOR_PER_COIN;
        return (minor / MINOR_PER_COIN) + "." + (cents < 10 ? "0" : "") + cents;
    }

    /**
     * The amount as players see it: dollars, without {@code .00} when there are no cents. For example
     * {@code "$1,250"}, {@code "$12.50"} or {@code "$0.01"}. Cents are never rounded away.
     */
    public String display() {
        return display(minor);
    }

    /**
     * Any number of minor units as dollars, for example {@code "$1,250"}, {@code "$12.50"} or
     * {@code "-$75.50"}. Unlike {@link Money} it takes negative amounts and amounts above
     * {@value #MAX_MINOR} (report totals and mismatches can be either), so every screen shows money the
     * same way. Exact: one minor unit is two decimals, so nothing is rounded.
     */
    public static String display(long minor) {
        return dollars(BigDecimal.valueOf(minor).movePointLeft(2));
    }

    /** Like {@link #display(long)}, with {@code +} in front of an amount above zero: {@code "+$100"}, {@code "+$121.50"}. */
    public static String displaySigned(long minor) {
        return (minor > 0 ? "+" : "") + display(minor);
    }

    /** The smallest per-item price shown as a number; anything above zero but below it reads {@code "<$0.0001"}. */
    private static final BigDecimal SMALLEST_RATE = new BigDecimal("0.0001");

    /**
     * A price per item in minor units, which can have fractions, as dollars with up to four decimals,
     * rounded half up at the fourth: {@code "$0.0398"}, {@code "$1.25"}, {@code "$250"}. A price above
     * zero never shows as {@code "$0"}: below {@code $0.0001} it reads {@code "<$0.0001"}.
     */
    public static String displayRate(BigDecimal minor) {
        BigDecimal units = minor.movePointLeft(2).setScale(4, RoundingMode.HALF_UP);
        if (units.signum() == 0 && minor.signum() != 0) {
            return (minor.signum() < 0 ? "-" : "") + "<" + dollars(SMALLEST_RATE);
        }
        return dollars(units);
    }

    // "$" after the sign and a comma-grouped whole part. No decimals when the fraction is zero,
    // otherwise all of its digits but at least two ($12.50, $0.0398). Locale-independent.
    private static String dollars(BigDecimal units) {
        BigDecimal stripped = units.stripTrailingZeros();
        BigDecimal scaled = stripped.scale() <= 0 ? stripped.setScale(0) : stripped.setScale(Math.max(2, stripped.scale()));
        String plain = scaled.abs().toPlainString();
        int dot = plain.indexOf('.');
        String whole = dot < 0 ? plain : plain.substring(0, dot);
        StringBuilder grouped = new StringBuilder();
        for (int i = 0; i < whole.length(); i++) {
            if (i > 0 && (whole.length() - i) % 3 == 0) {
                grouped.append(',');
            }
            grouped.append(whole.charAt(i));
        }
        return (scaled.signum() < 0 ? "-" : "") + "$" + grouped + (dot < 0 ? "" : plain.substring(dot));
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
