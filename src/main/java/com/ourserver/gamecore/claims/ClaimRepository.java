package com.ourserver.gamecore.claims;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Storage for claims (migration V4). Each method runs on the caller's connection, inside the caller's
 * transaction, and opens none itself.
 */
interface ClaimRepository {

    void insert(Connection connection, Claim claim) throws SQLException;

    /** Claims active at {@code now} whose area shares a block column with {@code area}. */
    List<Claim> findActiveOverlapping(Connection connection, ClaimArea area, long now) throws SQLException;

    /** The claim active at {@code now} over this block column, if any. Active claims never overlap. */
    Optional<Claim> findActiveAt(Connection connection, UUID world, int x, int z, long now) throws SQLException;

    /** Whether a player account exists for this UUID. */
    boolean playerExists(Connection connection, UUID player) throws SQLException;

    /** Claims of an owner active at {@code now}. */
    List<Claim> findActiveByOwner(Connection connection, UUID owner, long now) throws SQLException;

    /** Every claim of an owner, active or expired, newest first. */
    List<Claim> findByOwner(Connection connection, UUID owner) throws SQLException;
}
