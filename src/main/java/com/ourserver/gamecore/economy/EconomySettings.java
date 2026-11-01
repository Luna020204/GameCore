package com.ourserver.gamecore.economy;

import java.math.BigInteger;

/**
 * Validated economy settings from {@code config.yml}.
 *
 * <p>Not read at startup yet; GameCore starts reading it when wallets are wired in.
 *
 * @param startingBalanceMinor what a newly created wallet is granted, in minor units
 *                             ({@value Money#MINOR_PER_COIN} minor = 1 coin), 0 to {@value Money#MAX_MINOR}
 */
public record EconomySettings(long startingBalanceMinor) {

    public static final String STARTING_BALANCE_KEY = "economy.starting-balance-minor";
    static final long DEFAULT_STARTING_BALANCE_MINOR = 0;

    public EconomySettings {
        if (startingBalanceMinor < 0 || startingBalanceMinor > Money.MAX_MINOR) {
            throw new IllegalArgumentException("startingBalanceMinor must be between 0 and " + Money.MAX_MINOR
                    + " minor, got: " + startingBalanceMinor);
        }
    }

    /** The starting balance as an amount; zero means new wallets start empty and no grant is written. */
    public Money startingBalance() {
        return Money.ofMinor(startingBalanceMinor);
    }

    /**
     * Builds settings from raw config values.
     *
     * @param startingBalanceMinor value of {@value #STARTING_BALANCE_KEY}: whole minor units, 0 to
     *                             {@value Money#MAX_MINOR}. Missing (null) means the default, 0
     * @throws IllegalArgumentException if the value is not a whole number or out of range
     */
    public static EconomySettings parse(Object startingBalanceMinor) {
        if (startingBalanceMinor == null) {
            return new EconomySettings(DEFAULT_STARTING_BALANCE_MINOR);
        }
        // Only whole numbers, never converted from text or fractions. YAML gives Integer or Long for
        // those, and BigInteger for numbers too large for a long; 1.5, 100.0, "100" or true are rejected.
        if (startingBalanceMinor instanceof BigInteger) {
            throw outOfRange(startingBalanceMinor);
        }
        if (!(startingBalanceMinor instanceof Integer || startingBalanceMinor instanceof Long)) {
            throw new IllegalArgumentException(STARTING_BALANCE_KEY + " must be a whole number of minor units, got: \""
                    + startingBalanceMinor + "\" (" + startingBalanceMinor.getClass().getSimpleName() + ")");
        }
        long minor = ((Number) startingBalanceMinor).longValue();
        if (minor < 0 || minor > Money.MAX_MINOR) {
            throw outOfRange(minor);
        }
        return new EconomySettings(minor);
    }

    private static IllegalArgumentException outOfRange(Object value) {
        return new IllegalArgumentException(STARTING_BALANCE_KEY + " must be between 0 and " + Money.MAX_MINOR
                + " minor units, got: " + value);
    }
}
