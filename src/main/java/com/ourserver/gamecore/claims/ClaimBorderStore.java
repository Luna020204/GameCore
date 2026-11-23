package com.ourserver.gamecore.claims;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Reads and writes a player's {@code /claim border} choice in {@code player_settings} (V10, MS-107).
 * Runs on the database thread with the connection it is given. A player without a row has it off.
 */
final class ClaimBorderStore {

    private ClaimBorderStore() {
    }

    /** Whether the player turned always-on claim borders on; false when they never chose. */
    static boolean load(Connection connection, UUID player) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT claim_borders FROM player_settings WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (ResultSet row = statement.executeQuery()) {
                return row.next() && row.getInt(1) == 1;
            }
        }
    }

    /** Stores the choice, creating the player's settings row if needed. The player must have an account. */
    static void save(Connection connection, UUID player, boolean shown, long now) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO player_settings (player_uuid, claim_borders, updated_at) VALUES (?, ?, ?)"
                        + " ON CONFLICT (player_uuid) DO UPDATE SET claim_borders = excluded.claim_borders,"
                        + " updated_at = excluded.updated_at")) {
            statement.setString(1, player.toString());
            statement.setInt(2, shown ? 1 : 0);
            statement.setLong(3, now);
            statement.executeUpdate();
        }
    }
}
