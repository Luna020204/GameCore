package com.ourserver.gamecore.economy;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * What a sale would pay right now ({@link SellService#quote}). Only an estimate: another sale before
 * the real one moves V, so the real sale may pay less.
 *
 * @param total     the sum of the parts
 * @param parts     what each bought resource would pay
 * @param notBought resources in the request that the server does not buy; they are not in the parts
 */
public record SaleQuote(Money total, Map<MarketResource, Money> parts, Set<MarketResource> notBought) {

    public SaleQuote {
        Objects.requireNonNull(total, "total");
        parts = Collections.unmodifiableMap(new EnumMap<>(Objects.requireNonNull(parts, "parts")));
        EnumSet<MarketResource> copy = EnumSet.noneOf(MarketResource.class);
        copy.addAll(Objects.requireNonNull(notBought, "notBought"));
        notBought = Collections.unmodifiableSet(copy);
    }
}
