package com.ourserver.gamecore.claims;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** {@link ClaimRepository} on the {@code claims} table (migration V4). Never opens or ends a transaction. */
final class SqliteClaimRepository implements ClaimRepository {

    private static final String COLUMNS =
            "SELECT claim_id, owner_uuid, world_uuid, min_x, min_z, max_x, max_z, created_at, expires_at FROM claims";

    private static final String INSERT = "INSERT INTO claims (claim_id, owner_uuid, world_uuid, min_x, min_z, max_x, max_z,"
            + " created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String ACTIVE_OVERLAPPING = COLUMNS + " WHERE world_uuid = ? AND min_x <= ? AND max_x >= ?"
            + " AND min_z <= ? AND max_z >= ? AND created_at <= ? AND expires_at > ? ORDER BY created_at";

    private static final String PLAYER_EXISTS = "SELECT 1 FROM players WHERE player_uuid = ?";

    private static final String BY_OWNER = COLUMNS + " WHERE owner_uuid = ? ORDER BY created_at DESC";

    private static final String ACTIVE_BY_OWNER = COLUMNS
            + " WHERE owner_uuid = ? AND created_at <= ? AND expires_at > ? ORDER BY created_at";

    @Override
    public void insert(Connection connection, Claim claim) throws SQLException {
        Objects.requireNonNull(claim, "claim");
        try (PreparedStatement statement = connection.prepareStatement(INSERT)) {
            ClaimArea area = claim.area();
            statement.setString(1, claim.claimId().toString());
            statement.setString(2, claim.owner().toString());
            statement.setString(3, area.world().toString());
            statement.setInt(4, area.minX());
            statement.setInt(5, area.minZ());
            statement.setInt(6, area.maxX());
            statement.setInt(7, area.maxZ());
            statement.setLong(8, claim.createdAt());
            statement.setLong(9, claim.expiresAt());
            statement.executeUpdate();
        }
    }

    @Override
    public List<Claim> findActiveOverlapping(Connection connection, ClaimArea area, long now) throws SQLException {
        Objects.requireNonNull(area, "area");
        try (PreparedStatement statement = connection.prepareStatement(ACTIVE_OVERLAPPING)) {
            statement.setString(1, area.world().toString());
            statement.setInt(2, area.maxX());
            statement.setInt(3, area.minX());
            statement.setInt(4, area.maxZ());
            statement.setInt(5, area.minZ());
            statement.setLong(6, now);
            statement.setLong(7, now);
            return read(statement);
        }
    }

    @Override
    public Optional<Claim> findActiveAt(Connection connection, UUID world, int x, int z, long now) throws SQLException {
        List<Claim> found = findActiveOverlapping(connection, new ClaimArea(world, x, z, x, z), now);
        return found.isEmpty() ? Optional.empty() : Optional.of(found.getFirst());
    }

    @Override
    public boolean playerExists(Connection connection, UUID player) throws SQLException {
        Objects.requireNonNull(player, "player");
        try (PreparedStatement statement = connection.prepareStatement(PLAYER_EXISTS)) {
            statement.setString(1, player.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    @Override
    public List<Claim> findActiveByOwner(Connection connection, UUID owner, long now) throws SQLException {
        Objects.requireNonNull(owner, "owner");
        try (PreparedStatement statement = connection.prepareStatement(ACTIVE_BY_OWNER)) {
            statement.setString(1, owner.toString());
            statement.setLong(2, now);
            statement.setLong(3, now);
            return read(statement);
        }
    }

    @Override
    public List<Claim> findByOwner(Connection connection, UUID owner) throws SQLException {
        Objects.requireNonNull(owner, "owner");
        try (PreparedStatement statement = connection.prepareStatement(BY_OWNER)) {
            statement.setString(1, owner.toString());
            return read(statement);
        }
    }

    private static List<Claim> read(PreparedStatement statement) throws SQLException {
        List<Claim> claims = new ArrayList<>();
        try (ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                claims.add(new Claim(UUID.fromString(result.getString(1)), UUID.fromString(result.getString(2)),
                        new ClaimArea(UUID.fromString(result.getString(3)), result.getInt(4), result.getInt(5),
                                result.getInt(6), result.getInt(7)),
                        result.getLong(8), result.getLong(9)));
            }
        }
        return claims;
    }
}
