package com.ourserver.gamecore.economy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.TreeMap;

/**
 * Validated price curves from {@code config.yml} (GC-203), one per sellable resource:
 *
 * <pre>
 * market:
 *   resources:
 *     iron:
 *       base-price: 150      # B, minor units per raw item; fractions allowed
 *       threshold: 100000    # T, raw items; whole number
 *       floor-price: 15      # L
 *       ceiling-price: 300   # H
 * </pre>
 *
 * A resource with none of the four keys is not bought by the server. One with only some of them is
 * an error, so a typo never silently stops a resource from being sold.
 *
 * @param curves the configured curves; resources without one are not bought
 */
public record MarketSettings(Map<MarketResource, PriceCurve> curves) {

    public static final String RESOURCES_PATH = "market.resources";
    static final String BASE_PRICE = "base-price";
    static final String THRESHOLD = "threshold";
    static final String FLOOR_PRICE = "floor-price";
    static final String CEILING_PRICE = "ceiling-price";

    // Prices are minor units per item: at most this many digits after the point.
    static final int MAX_PRICE_SCALE = 6;
    // A per-item price above the largest amount makes no sense and keeps the arithmetic small.
    static final BigDecimal MAX_PRICE = BigDecimal.valueOf(Money.MAX_MINOR);

    /** No resource is bought. */
    public static final MarketSettings NONE = new MarketSettings(Map.of());

    public MarketSettings {
        Objects.requireNonNull(curves, "curves");
        TreeMap<MarketResource, PriceCurve> copy = new TreeMap<>();
        curves.forEach((resource, curve) -> copy.put(Objects.requireNonNull(resource, "resource"),
                Objects.requireNonNull(curve, "curve")));
        curves = Collections.unmodifiableMap(copy);
    }

    /** These settings plus {@code more} curves (block prices); a resource in both keeps its configured curve. */
    public MarketSettings with(Map<MarketResource, PriceCurve> more) {
        Objects.requireNonNull(more, "more");
        Map<MarketResource, PriceCurve> merged = new TreeMap<>(more);
        merged.putAll(curves);
        return new MarketSettings(merged);
    }

    /** The curve of a resource, or empty when the server does not buy it. */
    public Optional<PriceCurve> curve(MarketResource resource) {
        Objects.requireNonNull(resource, "resource");
        return Optional.ofNullable(curves.get(resource));
    }

    /**
     * Builds settings from raw config values.
     *
     * @param config the raw value at a full config path (for example
     *               {@code market.resources.iron.base-price}), or null when there is none
     * @throws IllegalArgumentException naming the path, if a value is missing, not a number, out of
     *     range, or the four values do not make a valid curve
     */
    public static MarketSettings parse(Function<String, Object> config) {
        Objects.requireNonNull(config, "config");
        Map<MarketResource, PriceCurve> curves = new TreeMap<>();
        for (MarketResource resource : MarketResource.values()) {
            String prefix = RESOURCES_PATH + "." + resource.code() + ".";
            Object base = config.apply(prefix + BASE_PRICE);
            Object threshold = config.apply(prefix + THRESHOLD);
            Object floor = config.apply(prefix + FLOOR_PRICE);
            Object ceiling = config.apply(prefix + CEILING_PRICE);
            if (base == null && threshold == null && floor == null && ceiling == null) {
                continue;
            }
            try {
                curves.put(resource, new PriceCurve(price(prefix + BASE_PRICE, base), wholeNumber(prefix + THRESHOLD, threshold),
                        price(prefix + FLOOR_PRICE, floor), price(prefix + CEILING_PRICE, ceiling)));
            } catch (IllegalArgumentException e) {
                if (e.getMessage() != null && e.getMessage().startsWith(prefix)) {
                    throw e;
                }
                throw new IllegalArgumentException(prefix.substring(0, prefix.length() - 1) + ": " + e.getMessage(), e);
            }
        }
        return new MarketSettings(curves);
    }

    // A price: an integer, or a decimal written in config.yml. YAML reads 1.5 as a binary
    // floating-point number; its decimal text ("1.5") is what is used, never the binary value.
    private static BigDecimal price(String path, Object value) {
        if (value == null) {
            throw new IllegalArgumentException(path + " is missing");
        }
        BigDecimal price;
        if (value instanceof Integer || value instanceof Long || value instanceof BigInteger) {
            price = new BigDecimal(value.toString());
        } else if (value instanceof Number || value instanceof String) {
            try {
                price = new BigDecimal(value.toString().trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(path + " must be a number, got: \"" + value + "\"");
            }
        } else {
            throw new IllegalArgumentException(path + " must be a number, got: \"" + value + "\"");
        }
        price = price.stripTrailingZeros();
        if (price.scale() < 0) {
            price = price.setScale(0); // 150, not 1.5E+2
        }
        if (price.signum() <= 0 || price.compareTo(MAX_PRICE) > 0) {
            throw new IllegalArgumentException(path + " must be above 0 and at most " + Money.MAX_MINOR + ", got: " + value);
        }
        if (price.scale() > MAX_PRICE_SCALE) {
            throw new IllegalArgumentException(path + " has more than " + MAX_PRICE_SCALE + " decimal places: " + value);
        }
        return price;
    }

    private static long wholeNumber(String path, Object value) {
        if (value == null) {
            throw new IllegalArgumentException(path + " is missing");
        }
        if (!(value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(path + " must be a whole number, got: \"" + value + "\"");
        }
        long number = ((Number) value).longValue();
        if (number < 1 || number > MarketSale.MAX_RAW_QUANTITY) {
            throw new IllegalArgumentException(path + " must be between 1 and " + MarketSale.MAX_RAW_QUANTITY + ", got: " + value);
        }
        return number;
    }
}
