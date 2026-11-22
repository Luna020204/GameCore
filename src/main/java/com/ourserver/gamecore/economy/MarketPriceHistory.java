package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.database.DatabaseManager;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * The server buy price per resource over time (GDD 7.2 {@code market_price_history}). Sampled every
 * {@link #INTERVAL}; rows older than {@link #KEEP} are deleted when a new sample is written.
 *
 * <ul>
 *   <li>The market board uses it only to know whether it has watched a full day: until then the
 *       24-hour change shows "-" (GDD 3.4 "시세 부족하면 변동률 '-' 표시"). The change itself still
 *       comes from the exact supply 24 hours ago.</li>
 *   <li>Admins see the low and high price of a period (GDD 9.5 "자원별 글로벌 매입량과 하락률").</li>
 * </ul>
 */
public final class MarketPriceHistory {

    /** How often a price is sampled. */
    public static final Duration INTERVAL = Duration.ofMinutes(10);
    /** How long samples are kept. */
    public static final Duration KEEP = Duration.ofDays(30);

    private static final String INSERT = "INSERT OR IGNORE INTO market_price_history"
            + " (resource, recorded_at, price_minor, volume) VALUES (?, ?, ?, ?)";
    private static final String PRUNE = "DELETE FROM market_price_history WHERE recorded_at < ?";
    private static final String WATCHED = "SELECT 1 FROM market_price_history WHERE resource = ? AND recorded_at <= ? LIMIT 1";
    private static final String SINCE = "SELECT resource, price_minor FROM market_price_history WHERE recorded_at >= ?";

    private final DatabaseManager database;
    private final MarketSupply supply;
    private final PricingEngine pricing;
    private final Clock clock;

    MarketPriceHistory(DatabaseManager database, MarketSupply supply, PricingEngine pricing, Clock clock) {
        this.database = Objects.requireNonNull(database, "database");
        this.supply = Objects.requireNonNull(supply, "supply");
        this.pricing = Objects.requireNonNull(pricing, "pricing");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Samples every bought resource's price now and drops samples older than {@link #KEEP}. Returns the rows written. */
    public CompletableFuture<Integer> recordNow() {
        long now = clock.millis();
        return database.submit(connection -> {
            int written = 0;
            try (PreparedStatement insert = connection.prepareStatement(INSERT)) {
                for (MarketResource resource : MarketResource.values()) {
                    if (!pricing.buys(resource)) {
                        continue;
                    }
                    long volume = supply.volumeAt(connection, resource, now);
                    insert.setString(1, resource.code());
                    insert.setLong(2, now);
                    insert.setString(3, pricing.priceAt(resource, volume).orElseThrow().toPlainString());
                    insert.setLong(4, volume);
                    written += insert.executeUpdate();
                }
            }
            try (PreparedStatement prune = connection.prepareStatement(PRUNE)) {
                prune.setLong(1, now - KEEP.toMillis());
                prune.executeUpdate();
            }
            return written;
        });
    }

    /**
     * Whether a sample of {@code resource} exists from at or before {@code time}, on the caller's
     * connection. The board asks this for 24 hours ago plus one interval, so a day of sampling counts.
     */
    static boolean watchedSince(Connection connection, MarketResource resource, long time) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(WATCHED)) {
            statement.setString(1, resource.code());
            statement.setLong(2, time);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    /** The lowest and highest sampled price of each resource since {@code since}, in minor units per raw item. */
    public CompletableFuture<List<PriceRange>> ranges(long since) {
        return database.submit(connection -> {
            Map<MarketResource, BigDecimal[]> lowHigh = new EnumMap<>(MarketResource.class);
            Map<MarketResource, Integer> samples = new EnumMap<>(MarketResource.class);
            try (PreparedStatement statement = connection.prepareStatement(SINCE)) {
                statement.setLong(1, since);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        var resource = MarketResource.fromCode(rows.getString(1));
                        if (resource.isEmpty()) {
                            continue;
                        }
                        BigDecimal price = new BigDecimal(rows.getString(2));
                        lowHigh.merge(resource.get(), new BigDecimal[]{price, price},
                                (old, add) -> new BigDecimal[]{old[0].min(add[0]), old[1].max(add[1])});
                        samples.merge(resource.get(), 1, Integer::sum);
                    }
                }
            }
            List<PriceRange> ranges = new ArrayList<>();
            for (Map.Entry<MarketResource, BigDecimal[]> entry : lowHigh.entrySet()) {
                ranges.add(new PriceRange(entry.getKey(), entry.getValue()[0], entry.getValue()[1], samples.get(entry.getKey())));
            }
            return List.copyOf(ranges);
        });
    }

    /** One resource's sampled price range over a period. Prices in minor units per raw item. */
    public record PriceRange(MarketResource resource, BigDecimal lowMinor, BigDecimal highMinor, int samples) {

        public PriceRange {
            Objects.requireNonNull(resource, "resource");
            Objects.requireNonNull(lowMinor, "lowMinor");
            Objects.requireNonNull(highMinor, "highMinor");
        }
    }
}
