package com.ourserver.gamecore.economy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.Optional;

/**
 * Prices for every server purchase (GC-203). Manual {@code /sell} and the auto-sell terminals both
 * settle through this one engine (GDD 3.2), with V read from {@link MarketSupply}.
 *
 * <p>Pure arithmetic: it reads no database and keeps no state, so a quote never changes the market.
 */
public final class PricingEngine {

    private final MarketSettings settings;

    public PricingEngine(MarketSettings settings) {
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    /** Whether the server buys this resource at all. */
    public boolean buys(MarketResource resource) {
        return settings.curve(resource).isPresent();
    }

    /** The price of the next raw item at volume V, in minor units with fractions; empty if not bought. */
    public Optional<BigDecimal> priceAt(MarketResource resource, long volume) {
        return settings.curve(resource).map(curve -> curve.priceAt(volume));
    }

    /**
     * What selling {@code quantity} raw items pays at volume V: the exact area under the curve,
     * rounded down to whole minor units, so the server never pays a fraction it does not have.
     *
     * @return empty if the server does not buy this resource
     * @throws IllegalArgumentException if the amount is above {@value Money#MAX_MINOR} minor, or
     *     {@code volume} is negative or {@code quantity} below 1
     */
    public Optional<Money> settle(MarketResource resource, long volume, long quantity) {
        return settings.curve(resource).map(curve -> toMoney(curve.gross(volume, quantity)));
    }

    static Money toMoney(BigDecimal grossMinor) {
        BigDecimal whole = grossMinor.setScale(0, RoundingMode.DOWN);
        if (whole.compareTo(BigDecimal.valueOf(Money.MAX_MINOR)) > 0) {
            throw new IllegalArgumentException("Sale pays " + whole + " minor, above the limit of " + Money.MAX_MINOR);
        }
        return Money.ofMinor(whole.longValueExact());
    }
}
