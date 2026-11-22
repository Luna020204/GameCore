package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.database.DatabaseManager;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * The 24-hour global supply per resource (GC-202, GDD 3.1): V, the raw items the server actually
 * bought in the last 24 hours, which drives the price.
 *
 * <ul>
 *   <li>Only completed server purchases count. Factory output, storage, player-to-player trades and
 *       condensing do not.</li>
 *   <li>A sale counts while it is less than 24 hours old: one sold exactly 24 hours ago no longer
 *       counts. Times are UTC epoch milliseconds, so restarts and time zones do not matter.</li>
 *   <li>Supply is recorded by the sell service (GC-204) in the same transaction as the payout, with
 *       {@link #record}, and read inside that transaction with {@link #volumeAt}, so two sales of
 *       one resource never use the same V.</li>
 * </ul>
 */
public final class MarketSupply {

    /** How far back supply counts. */
    public static final Duration WINDOW = Duration.ofHours(24);

    private final DatabaseManager database;
    private final MarketSupplyRepository repository;
    private final Clock clock;

    MarketSupply(DatabaseManager database, MarketSupplyRepository repository, Clock clock) {
        this.database = Objects.requireNonNull(database, "database");
        this.repository = Objects.requireNonNull(repository, "repository");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * V for a resource now, read on the database thread. For display and quotes; a sale reads it
     * with {@link #volumeAt} inside its own transaction instead.
     */
    public CompletableFuture<Long> recentVolume(MarketResource resource) {
        Objects.requireNonNull(resource, "resource");
        long now = clock.millis();
        return database.submit(connection -> volumeAt(connection, resource, now));
    }

    /** V for a resource at {@code now}, on the caller's connection and transaction. */
    long volumeAt(Connection connection, MarketResource resource, long now) throws SQLException {
        return repository.volumeSince(connection, resource, windowStart(now));
    }

    /**
     * V as it was at {@code then}: sales in the 24 hours before {@code then}. Used for the 24-hour
     * price change on the market board; on the caller's connection.
     */
    long volumeAsOf(Connection connection, MarketResource resource, long then) throws SQLException {
        return repository.volumeBetween(connection, resource, windowStart(then), then);
    }

    /** Records one resource of a sale, on the caller's connection and transaction. */
    void record(Connection connection, MarketSale sale) throws SQLException {
        repository.record(connection, sale);
    }

    /** Sales at or before this time no longer count at {@code now}. */
    static long windowStart(long now) {
        return now - WINDOW.toMillis();
    }
}
