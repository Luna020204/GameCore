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

    /**
     * Claims that expired after {@code sinceExclusive} and at or before {@code now} and share a
     * block column with {@code area}: the ones still in their 30-minute lockout (GC-106).
     */
    List<Claim> findRecentlyExpiredOverlapping(Connection connection, ClaimArea area, long sinceExclusive, long now)
            throws SQLException;

    /** Whether a player account exists for this UUID. */
    boolean playerExists(Connection connection, UUID player) throws SQLException;

    /** Claims of an owner active at {@code now}. */
    List<Claim> findActiveByOwner(Connection connection, UUID owner, long now) throws SQLException;

    /** Every claim active at {@code now}, with its members, for loading the index. */
    List<ActiveClaim> loadActive(Connection connection, long now) throws SQLException;

    /** Gives a player a role in a claim, replacing any role they had. */
    void setMember(Connection connection, UUID claimId, UUID player, ClaimRole role, long now) throws SQLException;

    /** Removes a player from a claim; false if they were not a member. */
    boolean removeMember(Connection connection, UUID claimId, UUID player) throws SQLException;

    /** Moves an active claim's expiry; false if it was not active at {@code now} any more. */
    boolean extendExpiry(Connection connection, UUID claimId, long newExpiresAt, long now) throws SQLException;

    /** Whether this player has used their starter voucher. */
    boolean starterUsed(Connection connection, UUID player) throws SQLException;

    /** Records the starter voucher as used for this claim. Fails if it was used already. */
    void useStarter(Connection connection, UUID player, UUID claimId, long now) throws SQLException;

    /** Every claim of an owner, active or expired, newest first. */
    List<Claim> findByOwner(Connection connection, UUID owner) throws SQLException;
}
