package com.ourserver.gamecore.economy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Checks at startup that the database's ledger entry types match the {@link LedgerEntryType}
 * constants. Every constant must exist with the same sides, or the wallet service could write
 * entries the database would refuse, or worse, ones that mean something else. Types only the
 * database knows are allowed (a later migration added them) and are logged: this version cannot
 * write them.
 *
 * <p>Runs on the caller's connection, read-only. GameCore does not start if it fails; see
 * {@link EconomyServices#verifyLedgerTypes}.
 */
final class LedgerTypeCheck {

    private static final String SELECT_TYPES = "SELECT type, has_from, has_to FROM ledger_entry_types";

    private LedgerTypeCheck() {
    }

    /**
     * @throws IllegalStateException if a constant is missing from the database or has other sides there
     */
    static void check(Connection connection, Logger logger) throws SQLException {
        Objects.requireNonNull(logger, "logger");
        Map<String, boolean[]> stored = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(SELECT_TYPES);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                stored.put(result.getString("type"),
                        new boolean[]{result.getInt("has_from") == 1, result.getInt("has_to") == 1});
            }
        }
        List<String> problems = new ArrayList<>();
        for (LedgerEntryType type : LedgerEntryType.values()) {
            boolean[] sides = stored.remove(type.code());
            if (sides == null) {
                problems.add(type.code() + " is missing from the database");
            } else if (sides[0] != type.hasFrom() || sides[1] != type.hasTo()) {
                problems.add(type.code() + " has has_from=" + sides[0] + ", has_to=" + sides[1]
                        + " in the database but hasFrom=" + type.hasFrom() + ", hasTo=" + type.hasTo() + " in code");
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Ledger entry types do not match the database: " + String.join("; ", problems));
        }
        for (String unknown : stored.keySet().stream().sorted().toList()) {
            logger.warning("Ledger entry type " + unknown + " exists in the database but not in this version of"
                    + " GameCore; entries of that type can be read but not written");
        }
    }
}
