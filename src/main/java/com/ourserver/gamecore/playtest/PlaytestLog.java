package com.ourserver.gamecore.playtest;

import com.ourserver.gamecore.database.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * GDD 9.5 playtest metrics. Records the first time a player reaches a recorded milestone and builds
 * the report from that table plus the claims and ledger tables. All work runs on the database thread.
 */
public final class PlaytestLog {

    // Ledger reasons that mark a milestone; they must match the reasons the services write.
    static final String MANUAL_SALE_REASON = "market.sell";
    static final String AUTO_SALE_REASON = "terminal.sell";
    static final String RENEWAL_REASON = "claim.renewal";

    private static final String REPORT = "SELECT p.player_uuid, p.last_known_name, p.first_seen_at,"
            + " (SELECT MIN(c.created_at) FROM claims c WHERE c.owner_uuid = p.player_uuid),"
            + " (SELECT MIN(l.created_at) FROM ledger_entries l WHERE l.to_uuid = p.player_uuid AND l.reason = ?),"
            + " (SELECT MIN(l.created_at) FROM ledger_entries l WHERE l.to_uuid = p.player_uuid AND l.reason = ?),"
            + " (SELECT MIN(l.created_at) FROM ledger_entries l WHERE l.from_uuid = p.player_uuid AND l.reason = ?)"
            + " FROM players p ORDER BY p.first_seen_at, p.player_uuid";

    private final DatabaseManager database;
    private final Clock clock;

    public PlaytestLog(DatabaseManager database, Clock clock) {
        this.database = Objects.requireNonNull(database, "database");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Stores that {@code player} reached {@code milestone} now, unless they reached it before.
     * True if this was the first time. The player must already have an account (they are online).
     */
    public CompletableFuture<Boolean> reach(UUID player, PlaytestMilestone milestone) {
        Objects.requireNonNull(player, "player");
        if (!Objects.requireNonNull(milestone, "milestone").recorded()) {
            throw new IllegalArgumentException(milestone + " is read from another table, not recorded");
        }
        long now = clock.millis();
        return database.submit(connection -> insert(connection, player, milestone, now));
    }

    /** Every known player, earliest first join first, with the milestones they reached. */
    public CompletableFuture<List<PlaytestRow>> report() {
        return database.submit(PlaytestLog::read);
    }

    static boolean insert(Connection connection, UUID player, PlaytestMilestone milestone, long at) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT OR IGNORE INTO playtest_milestones (player_uuid, milestone, reached_at) VALUES (?, ?, ?)")) {
            statement.setString(1, player.toString());
            statement.setString(2, milestone.code());
            statement.setLong(3, at);
            return statement.executeUpdate() == 1;
        }
    }

    static List<PlaytestRow> read(Connection connection) throws SQLException {
        Map<UUID, Map<PlaytestMilestone, Long>> recorded = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT player_uuid, milestone, reached_at FROM playtest_milestones");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                PlaytestMilestone milestone = PlaytestMilestone.fromCode(rows.getString(2));
                if (milestone != null) {
                    recorded.computeIfAbsent(UUID.fromString(rows.getString(1)), id -> new EnumMap<>(PlaytestMilestone.class))
                            .put(milestone, rows.getLong(3));
                }
            }
        }
        List<PlaytestRow> report = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(REPORT)) {
            statement.setString(1, MANUAL_SALE_REASON);
            statement.setString(2, AUTO_SALE_REASON);
            statement.setString(3, RENEWAL_REASON);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    UUID player = UUID.fromString(rows.getString(1));
                    Map<PlaytestMilestone, Long> reached = new EnumMap<>(PlaytestMilestone.class);
                    reached.putAll(recorded.getOrDefault(player, Map.of()));
                    put(reached, PlaytestMilestone.FIRST_CLAIM, rows, 4);
                    put(reached, PlaytestMilestone.MANUAL_SALE, rows, 5);
                    put(reached, PlaytestMilestone.AUTO_SALE, rows, 6);
                    put(reached, PlaytestMilestone.CLAIM_RENEWAL, rows, 7);
                    report.add(new PlaytestRow(player, rows.getString(2), rows.getLong(3), reached));
                }
            }
        }
        return report;
    }

    private static void put(Map<PlaytestMilestone, Long> reached, PlaytestMilestone milestone, ResultSet rows, int column)
            throws SQLException {
        long at = rows.getLong(column);
        if (!rows.wasNull()) {
            reached.put(milestone, at);
        }
    }
}
