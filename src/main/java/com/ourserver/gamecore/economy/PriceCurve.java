package com.ourserver.gamecore.economy;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * One resource's server buy price as a function of V, the raw items the server bought in the last
 * 24 hours (GC-203, GDD 3.1~3.2). Prices are minor units per raw item and may have fractions.
 *
 * <pre>
 * P(V) = clamp(2B / (1 + V/T), L, H) = clamp(2BT / (T + V), L, H)
 * </pre>
 *
 * With no sales the price is 2B (capped at H); at V = T it is B; it keeps falling towards L but
 * never below it. A sale of q raw items is paid the exact area under the curve,
 * {@code Gross(V, q) = ∫ P(x) dx from V to V + q}, never the starting price times q and never an
 * approximation in steps. Splitting a sale in two with no other sale in between pays the same.
 *
 * <p>The function is the GDD's candidate; its numbers are not approved yet (see docs/market.md).
 *
 * @param basePrice    B, minor units per raw item: the price at V = T
 * @param threshold    T, raw items
 * @param floorPrice   L, the lowest price; positive, so the server always pays something
 * @param ceilingPrice H, the highest price
 */
public record PriceCurve(BigDecimal basePrice, long threshold, BigDecimal floorPrice, BigDecimal ceilingPrice) {

    public PriceCurve {
        Objects.requireNonNull(basePrice, "basePrice");
        Objects.requireNonNull(floorPrice, "floorPrice");
        Objects.requireNonNull(ceilingPrice, "ceilingPrice");
        if (basePrice.signum() <= 0) {
            throw new IllegalArgumentException("Base price must be positive, got " + basePrice);
        }
        if (threshold < 1) {
            throw new IllegalArgumentException("Threshold must be at least 1, got " + threshold);
        }
        if (floorPrice.signum() <= 0) {
            throw new IllegalArgumentException("Floor price must be positive, got " + floorPrice);
        }
        if (ceilingPrice.compareTo(floorPrice) < 0) {
            throw new IllegalArgumentException("Ceiling price " + ceilingPrice + " is below the floor " + floorPrice);
        }
    }

    /** P(V), the price of the next raw item when V raw items were sold in the last 24 hours. */
    public BigDecimal priceAt(long volume) {
        requireNonNegative(volume, "volume");
        return clamp(unclamped(BigDecimal.valueOf(volume)));
    }

    /**
     * Gross(V, q): what selling {@code quantity} raw items pays when V is {@code volume}, in minor
     * units with fractions. Rounding to whole minor units is the caller's choice.
     */
    public BigDecimal gross(long volume, long quantity) {
        requireNonNegative(volume, "volume");
        if (quantity < 1) {
            throw new IllegalArgumentException("Quantity must be at least 1, got " + quantity);
        }
        BigDecimal from = BigDecimal.valueOf(volume);
        BigDecimal to = from.add(BigDecimal.valueOf(quantity));
        BigDecimal twoBT = twoBT();
        BigDecimal t = BigDecimal.valueOf(threshold);
        // P is falling: it is H up to ceilingEnd, the formula up to floorStart, and L after that.
        BigDecimal ceilingEnd = twoBT.divide(ceilingPrice, DecimalMath.CONTEXT).subtract(t);
        BigDecimal floorStart = twoBT.divide(floorPrice, DecimalMath.CONTEXT).subtract(t);

        BigDecimal total = BigDecimal.ZERO;
        total = total.add(ceilingPrice.multiply(overlap(from, to, null, ceilingEnd), DecimalMath.CONTEXT));
        BigDecimal curveFrom = max(from, ceilingEnd);
        BigDecimal curveTo = min(to, floorStart);
        if (curveTo.compareTo(curveFrom) > 0) {
            BigDecimal ratio = t.add(curveTo).divide(t.add(curveFrom), DecimalMath.CONTEXT);
            total = total.add(twoBT.multiply(DecimalMath.ln(ratio), DecimalMath.CONTEXT));
        }
        total = total.add(floorPrice.multiply(overlap(from, to, floorStart, null), DecimalMath.CONTEXT));
        return total;
    }

    private BigDecimal twoBT() {
        return basePrice.multiply(BigDecimal.valueOf(threshold).multiply(BigDecimal.TWO), DecimalMath.CONTEXT);
    }

    private BigDecimal unclamped(BigDecimal volume) {
        return twoBT().divide(BigDecimal.valueOf(threshold).add(volume), DecimalMath.CONTEXT);
    }

    private BigDecimal clamp(BigDecimal price) {
        return min(max(price, floorPrice), ceilingPrice);
    }

    // Length of [from, to] inside [lower, upper]; a null bound is unbounded.
    private static BigDecimal overlap(BigDecimal from, BigDecimal to, BigDecimal lower, BigDecimal upper) {
        BigDecimal start = lower == null ? from : max(from, lower);
        BigDecimal end = upper == null ? to : min(to, upper);
        return end.compareTo(start) > 0 ? end.subtract(start) : BigDecimal.ZERO;
    }

    private static BigDecimal max(BigDecimal a, BigDecimal b) {
        return a.compareTo(b) >= 0 ? a : b;
    }

    private static BigDecimal min(BigDecimal a, BigDecimal b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    private static void requireNonNegative(long value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must not be negative, got " + value);
        }
    }
}
