package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.economy.Money;

import java.util.List;
import java.util.Optional;

/**
 * Claim rental prices (GC-104, GDD 2.4, the confirmed initial test rates): $0.20 per block per day,
 * 3, 7 or 30 days, with 0%, 10% or 25% off.
 *
 * <pre>
 * Price = ceil(Area × 0.20 × Days × Multiplier)   in whole coins
 * </pre>
 *
 * For example 1,024 blocks cost 615 coins for 3 days, 1,291 for 7 and 4,608 for 30; 32,768 blocks for
 * 30 days cost 147,456. All arithmetic is in whole numbers: 0.20 × multiplier is
 * {@code percent / 500}.
 */
public final class ClaimPricing {

    /** The rental periods a claim can be bought or renewed for, shortest first. */
    public static final List<Integer> DURATIONS = List.of(3, 7, 30);

    private ClaimPricing() {
    }

    /** The multiplier for a period in percent, or empty if it is not a rental period. */
    static Optional<Integer> percent(int days) {
        return switch (days) {
            case 3 -> Optional.of(100);
            case 7 -> Optional.of(90);
            case 30 -> Optional.of(75);
            default -> Optional.empty();
        };
    }

    /**
     * What renting {@code area} blocks for {@code days} costs, rounded up to a whole coin.
     *
     * @throws IllegalArgumentException if {@code days} is not 3, 7 or 30, or {@code area} is not positive
     */
    public static Money price(long area, int days) {
        int percent = percent(days).orElseThrow(() ->
                new IllegalArgumentException("A claim is rented for 3, 7 or 30 days, not " + days));
        if (area < 1) {
            throw new IllegalArgumentException("Area must be positive: " + area);
        }
        long numerator = Math.multiplyExact(Math.multiplyExact(area, days), percent);
        long coins = Math.ceilDiv(numerator, 500L);
        return Money.ofMinor(Math.multiplyExact(coins, Money.MINOR_PER_COIN));
    }
}
