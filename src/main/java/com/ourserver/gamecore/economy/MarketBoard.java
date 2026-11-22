package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.database.DatabaseManager;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * The public market board behind {@code /market} (GC-206, GDD 3.3). Shows, for each resource the
 * server buys, the current buy price, whether it went up or down, and the change over 24 hours.
 * The real volumes and the price function stay hidden. Read-only: looking never changes the market.
 */
public final class MarketBoard {

    private final DatabaseManager database;
    private final MarketSupply supply;
    private final PricingEngine pricing;
    private final Clock clock;

    MarketBoard(DatabaseManager database, MarketSupply supply, PricingEngine pricing, Clock clock) {
        this.database = Objects.requireNonNull(database, "database");
        this.supply = Objects.requireNonNull(supply, "supply");
        this.pricing = Objects.requireNonNull(pricing, "pricing");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** One line per bought resource, in {@link MarketResource} order; empty if the server buys nothing. */
    public CompletableFuture<List<MarketPrice>> prices() {
        long now = clock.millis();
        long dayAgo = now - MarketSupply.WINDOW.toMillis();
        return database.submit(connection -> {
            List<MarketPrice> prices = new ArrayList<>();
            for (MarketResource resource : MarketResource.values()) {
                if (!pricing.buys(resource)) {
                    continue;
                }
                long volumeNow = supply.volumeAt(connection, resource, now);
                long volumeThen = supply.volumeAsOf(connection, resource, dayAgo);
                // GDD 3.4: "-" until the price has been sampled for a full day.
                boolean watchedADay = MarketPriceHistory.watchedSince(connection, resource,
                        dayAgo + MarketPriceHistory.INTERVAL.toMillis());
                prices.add(new MarketPrice(resource, pricing.priceAt(resource, volumeNow).orElseThrow(),
                        pricing.priceAt(resource, volumeThen).orElseThrow(), watchedADay));
            }
            return List.copyOf(prices);
        });
    }
}
