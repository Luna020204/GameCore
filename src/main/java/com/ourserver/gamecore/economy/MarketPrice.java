package com.ourserver.gamecore.economy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * One line of the public market board (GC-206, GDD 3.3): the server's buy price now, its trend and
 * its change over 24 hours. The volume behind it and the price function are deliberately not here.
 *
 * @param resource   the resource
 * @param priceNow   the price of the next raw item now, minor units with fractions
 * @param priceDayAgo the price of the next raw item 24 hours ago
 * @param dayAgoKnown false while the price history does not yet reach back a full day, so the
 *                    24-hour change is shown as "-" (GDD 3.4)
 */
public record MarketPrice(MarketResource resource, BigDecimal priceNow, BigDecimal priceDayAgo, boolean dayAgoKnown) {

    /** Changes smaller than this, in percent, count as steady. */
    static final BigDecimal STEADY_PERCENT = new BigDecimal("0.1");

    public MarketPrice {
        Objects.requireNonNull(resource, "resource");
        Objects.requireNonNull(priceNow, "priceNow");
        Objects.requireNonNull(priceDayAgo, "priceDayAgo");
        if (priceNow.signum() <= 0 || priceDayAgo.signum() <= 0) {
            throw new IllegalArgumentException("Prices are always positive: " + priceNow + ", " + priceDayAgo);
        }
    }

    /** A price whose 24-hour change is known. */
    public MarketPrice(MarketResource resource, BigDecimal priceNow, BigDecimal priceDayAgo) {
        this(resource, priceNow, priceDayAgo, true);
    }

    /** The 24-hour change in percent, to two decimals: positive when the price rose. */
    public BigDecimal changePercent() {
        return priceNow.subtract(priceDayAgo)
                .multiply(BigDecimal.valueOf(100))
                .divide(priceDayAgo, 2, RoundingMode.HALF_EVEN);
    }

    /** Up, down or steady over 24 hours. */
    public Trend trend() {
        if (!dayAgoKnown) {
            return Trend.UNKNOWN;
        }
        BigDecimal change = changePercent();
        if (change.abs().compareTo(STEADY_PERCENT) < 0) {
            return Trend.STEADY;
        }
        return change.signum() > 0 ? Trend.UP : Trend.DOWN;
    }

    /** The price now in dollars per raw item, with at most four decimals, for display. */
    public BigDecimal coinsNow() {
        BigDecimal coins = priceNow.divide(BigDecimal.valueOf(Money.MINOR_PER_COIN), 4, RoundingMode.HALF_EVEN)
                .stripTrailingZeros();
        return coins.scale() < 2 ? coins.setScale(2) : coins;
    }

    /** The direction of the 24-hour change. */
    public enum Trend {
        UP, DOWN, STEADY,
        /** Not enough price history yet (GDD 3.4): shown as "-". */
        UNKNOWN
    }
}
