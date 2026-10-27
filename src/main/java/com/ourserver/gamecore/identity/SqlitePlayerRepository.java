package com.ourserver.gamecore.identity;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** {@link PlayerRepository} on the {@code players} table (migration V1). */
final class SqlitePlayerRepository implements PlayerRepository {

    static final String SELECT_COLUMNS = "SELECT player_uuid, last_known_name, first_seen_at, last_seen_at FROM players";

    private static final String FIND = SELECT_COLUMNS + " WHERE player_uuid = ?";

    private static final String INSERT_IF_ABSENT = "INSERT INTO players"
            + " (player_uuid, last_known_name, first_seen_at, last_seen_at) VALUES (?, ?, ?, ?)"
            + " ON CONFLICT (player_uuid) DO NOTHING";

    // The right-hand sides read the row as it was before the update, so the CASE compares
    // against the old last_seen_at. first_seen_at is never written here.
    private static final String RECORD_SEEN = "UPDATE players SET"
            + " last_known_name = CASE WHEN ? >= last_seen_at THEN ? ELSE last_known_name END,"
            + " last_seen_at = max(last_seen_at, ?)"
            + " WHERE player_uuid = ?";

    @Override
    public Optional<PlayerAccount> find(Connection connection, UUID id) throws SQLException {
        Objects.requireNonNull(id, "id");
        try (PreparedStatement statement = connection.prepareStatement(FIND)) {
            statement.setString(1, id.toString());
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                return Optional.of(readAccount(result));
            }
        }
    }

    @Override
    public boolean insertIfAbsent(Connection connection, PlayerAccount account) throws SQLException {
        Objects.requireNonNull(account, "account");
        try (PreparedStatement statement = connection.prepareStatement(INSERT_IF_ABSENT)) {
            statement.setString(1, account.id().toString());
            statement.setString(2, account.lastKnownName());
            statement.setLong(3, account.firstSeenAt());
            statement.setLong(4, account.lastSeenAt());
            return statement.executeUpdate() == 1;
        }
    }

    @Override
    public boolean recordSeen(Connection connection, UUID id, String name, long seenAt) throws SQLException {
        Objects.requireNonNull(id, "id");
        PlayerAccount.checkName(name);
        try (PreparedStatement statement = connection.prepareStatement(RECORD_SEEN)) {
            statement.setLong(1, seenAt);
            statement.setString(2, name);
            statement.setLong(3, seenAt);
            statement.setString(4, id.toString());
            return statement.executeUpdate() == 1;
        }
    }

    /**
     * Reads the current row of a query that selects {@link #SELECT_COLUMNS}. A row the table
     * constraints should have prevented (a UUID not in canonical form, a blank name, a
     * non-integer time, last seen before first seen) is reported as an {@link SQLException}
     * instead of being returned. It only sees the rows its query selected: {@link #find} selects
     * by exact canonical UUID text, so it never reaches a row whose UUID text is not canonical.
     */
    static PlayerAccount readAccount(ResultSet result) throws SQLException {
        String storedId = result.getString("player_uuid");
        try {
            UUID id = UUID.fromString(Objects.requireNonNull(storedId, "player_uuid"));
            if (!id.toString().equals(storedId)) {
                throw new IllegalArgumentException("player_uuid is not in canonical form");
            }
            return new PlayerAccount(id, result.getString("last_known_name"),
                    readMillis(result, "first_seen_at"), readMillis(result, "last_seen_at"));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new SQLException("Corrupt players row (player_uuid " + storedId + "): " + e.getMessage(), e);
        }
    }

    private static long readMillis(ResultSet result, String column) throws SQLException {
        Object value = result.getObject(column);
        if (!(value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(column + " is not an integer: " + value);
        }
        return ((Number) value).longValue();
    }
}
