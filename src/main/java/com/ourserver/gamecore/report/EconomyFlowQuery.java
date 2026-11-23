package com.ourserver.gamecore.report;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Reads an {@link EconomyFlow} from the ledger on the caller's connection. Read-only. */
final class EconomyFlowQuery {

    /** Players listed in the report, at most. */
    static final int MAX_PLAYERS = 10;

    private static final String BY_REASON =
            "SELECT type, reason, COUNT(*), SUM(amount_minor) FROM ledger_entries WHERE created_at >= ?"
                    + " GROUP BY type, reason ORDER BY SUM(amount_minor) DESC, reason";
    private static final String SALE_INCOME =
            "SELECT to_uuid, SUM(amount_minor) FROM ledger_entries WHERE created_at >= ? AND to_uuid IS NOT NULL"
                    + " AND reason IN ('market.sell', 'terminal.sell') GROUP BY to_uuid";
    private static final String CLAIM_SPEND =
            "SELECT from_uuid, SUM(amount_minor) FROM ledger_entries WHERE created_at >= ? AND from_uuid IS NOT NULL"
                    + " AND reason IN ('claim.purchase', 'claim.renewal', 'claim.paper') GROUP BY from_uuid";
    private static final String NAME = "SELECT last_known_name FROM players WHERE player_uuid = ?";

    private EconomyFlowQuery() {
    }

    static EconomyFlow read(Connection connection, long since) throws SQLException {
        List<EconomyFlow.ReasonTotal> minted = new ArrayList<>();
        List<EconomyFlow.ReasonTotal> sunk = new ArrayList<>();
        List<EconomyFlow.ReasonTotal> moved = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(BY_REASON)) {
            statement.setLong(1, since);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    EconomyFlow.ReasonTotal total = new EconomyFlow.ReasonTotal(rows.getString(2), rows.getLong(3), rows.getLong(4));
                    switch (rows.getString(1)) {
                        case "MINT" -> minted.add(total);
                        case "SINK" -> sunk.add(total);
                        default -> moved.add(total);
                    }
                }
            }
        }
        Map<UUID, long[]> perPlayer = new HashMap<>();
        sumInto(connection, SALE_INCOME, since, perPlayer, 0);
        sumInto(connection, CLAIM_SPEND, since, perPlayer, 1);
        List<EconomyFlow.PlayerFlow> players = new ArrayList<>();
        for (Map.Entry<UUID, long[]> entry : perPlayer.entrySet()) {
            players.add(new EconomyFlow.PlayerFlow(entry.getKey(), name(connection, entry.getKey()),
                    entry.getValue()[0], entry.getValue()[1]));
        }
        players.sort((a, b) -> {
            int byTotal = Long.compare(b.saleIncomeMinor() + b.claimSpendMinor(), a.saleIncomeMinor() + a.claimSpendMinor());
            return byTotal != 0 ? byTotal : a.name().compareTo(b.name());
        });
        return new EconomyFlow(minted, sunk, moved, players.subList(0, Math.min(players.size(), MAX_PLAYERS)));
    }

    private static void sumInto(Connection connection, String sql, long since, Map<UUID, long[]> perPlayer, int column)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, since);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    perPlayer.computeIfAbsent(UUID.fromString(rows.getString(1)), ignored -> new long[2])[column] = rows.getLong(2);
                }
            }
        }
    }

    private static String name(Connection connection, UUID player) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(NAME)) {
            statement.setString(1, player.toString());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getString(1) : player.toString();
            }
        }
    }
}
