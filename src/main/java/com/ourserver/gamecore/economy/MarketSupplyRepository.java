package com.ourserver.gamecore.economy;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Storage for completed server purchases (migration V3). Each method runs on the caller's
 * connection, inside the caller's transaction, and opens none itself.
 */
interface MarketSupplyRepository {

    /**
     * Records one resource of a sale. The sale's ledger entry must already exist; a second record
     * for the same transaction and resource fails with the database's UNIQUE error.
     */
    void record(Connection connection, MarketSale sale) throws SQLException;

    /** Raw items of {@code resource} sold strictly after {@code sinceExclusive} (epoch ms). */
    long volumeSince(Connection connection, MarketResource resource, long sinceExclusive) throws SQLException;

    /** Raw items of {@code resource} sold after {@code fromExclusive} and at or before {@code toInclusive}. */
    long volumeBetween(Connection connection, MarketResource resource, long fromExclusive, long toInclusive)
            throws SQLException;
}
