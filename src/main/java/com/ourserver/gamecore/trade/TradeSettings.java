package com.ourserver.gamecore.trade;

import java.time.Duration;
import java.util.function.Function;

/**
 * The player market's rules from {@code config.yml}:
 *
 * <pre>
 * trade:
 *   max-listings: 10     # active listings per player
 *   listing-hours: 48    # how long a listing stays up before it comes back to the seller
 *   fee-percent: 5       # what the server keeps of each sale; it leaves the economy
 * </pre>
 */
public record TradeSettings(int maxListings, Duration listingDuration, int feePercent) {

    public static final String MAX_LISTINGS_KEY = "trade.max-listings";
    public static final String LISTING_HOURS_KEY = "trade.listing-hours";
    public static final String FEE_PERCENT_KEY = "trade.fee-percent";

    public TradeSettings {
        if (maxListings < 1 || maxListings > 54) {
            throw new IllegalArgumentException(MAX_LISTINGS_KEY + " must be 1-54, got " + maxListings);
        }
        if (listingDuration.compareTo(Duration.ofHours(1)) < 0 || listingDuration.compareTo(Duration.ofDays(30)) > 0) {
            throw new IllegalArgumentException(LISTING_HOURS_KEY + " must be 1-720, got " + listingDuration.toHours());
        }
        if (feePercent < 0 || feePercent > 50) {
            throw new IllegalArgumentException(FEE_PERCENT_KEY + " must be 0-50, got " + feePercent);
        }
    }

    public static TradeSettings parse(Function<String, Object> config) {
        return new TradeSettings(whole(config, MAX_LISTINGS_KEY, 10), Duration.ofHours(whole(config, LISTING_HOURS_KEY, 48)),
                whole(config, FEE_PERCENT_KEY, 5));
    }

    private static int whole(Function<String, Object> config, String key, int fallback) {
        Object value = config.apply(key);
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof Integer number)) {
            throw new IllegalArgumentException(key + " must be a whole number, got: \"" + value + "\"");
        }
        return number;
    }
}
