package com.ourserver.gamecore.economy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;

/**
 * {@link MarketSupplyRepository} on the {@code market_sales} table (migration V3). Every method runs
 * on the caller's connection; none begins, commits or rolls back a transaction.
 */
final class SqliteMarketSupplyRepository implements MarketSupplyRepository {

    private static final String INSERT =
            "INSERT INTO market_sales (transaction_id, resource, raw_quantity, sold_at) VALUES (?, ?, ?, ?)";

    // Uses the (resource, sold_at) index.
    private static final String VOLUME_SINCE =
            "SELECT coalesce(sum(raw_quantity), 0) FROM market_sales WHERE resource = ? AND sold_at > ?";

    private static final String VOLUME_BETWEEN = "SELECT coalesce(sum(raw_quantity), 0) FROM market_sales"
            + " WHERE resource = ? AND sold_at > ? AND sold_at <= ?";

    @Override
    public void record(Connection connection, MarketSale sale) throws SQLException {
        Objects.requireNonNull(sale, "sale");
        try (PreparedStatement statement = connection.prepareStatement(INSERT)) {
            statement.setString(1, sale.transactionId().value());
            statement.setString(2, sale.resource().code());
            statement.setLong(3, sale.rawQuantity());
            statement.setLong(4, sale.soldAt());
            statement.executeUpdate();
        }
    }

    @Override
    public long volumeSince(Connection connection, MarketResource resource, long sinceExclusive) throws SQLException {
        Objects.requireNonNull(resource, "resource");
        try (PreparedStatement statement = connection.prepareStatement(VOLUME_SINCE)) {
            statement.setString(1, resource.code());
            statement.setLong(2, sinceExclusive);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getLong(1);
            }
        }
    }

    @Override
    public long volumeBetween(Connection connection, MarketResource resource, long fromExclusive, long toInclusive)
            throws SQLException {
        Objects.requireNonNull(resource, "resource");
        try (PreparedStatement statement = connection.prepareStatement(VOLUME_BETWEEN)) {
            statement.setString(1, resource.code());
            statement.setLong(2, fromExclusive);
            statement.setLong(3, toInclusive);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getLong(1);
            }
        }
    }
}
