package com.ourserver.gamecore.database;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * A unit of database work that runs on the database thread with the shared connection.
 *
 * <p>Implementations must not keep the connection after returning, and must not call back into
 * {@link DatabaseManager#submit(SqlWork)}: they are already on the database thread.
 */
@FunctionalInterface
public interface SqlWork<T> {

    T run(Connection connection) throws SQLException;
}
