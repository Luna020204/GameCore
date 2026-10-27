package com.ourserver.gamecore.database;

import java.util.List;

/**
 * The schema migrations GameCore applies at startup, in version order.
 *
 * <p>Append new migrations to the end with the next version number. Never change or remove
 * one that has been released.
 */
public final class Migrations {

    private static final String HEX = "[0-9a-f]";

    // A UUID in the form UUID.toString() writes: 8-4-4-4-12 lowercase hex digits. GLOB is
    // case-sensitive and matches the whole value, so this also fixes the length at 36.
    // Any UUID version and variant is accepted.
    private static final String UUID_PATTERN = HEX.repeat(8) + "-" + HEX.repeat(4) + "-" + HEX.repeat(4)
            + "-" + HEX.repeat(4) + "-" + HEX.repeat(12);

    /** GC-003 (MS-10): player accounts keyed by UUID. */
    static final Migration V1_PLAYERS = Migration.ofStatements(1, "Create players table",
            "CREATE TABLE players ("
                    + " player_uuid TEXT NOT NULL PRIMARY KEY,"
                    + " last_known_name TEXT NOT NULL,"
                    + " first_seen_at INTEGER NOT NULL,"
                    + " last_seen_at INTEGER NOT NULL,"
                    + " CHECK (typeof(player_uuid) = 'text' AND player_uuid GLOB '" + UUID_PATTERN + "'),"
                    + " CHECK (typeof(last_known_name) = 'text'"
                    + " AND length(last_known_name) BETWEEN 1 AND 64 AND trim(last_known_name) <> ''),"
                    + " CHECK (typeof(first_seen_at) = 'integer' AND typeof(last_seen_at) = 'integer'),"
                    + " CHECK (last_seen_at >= first_seen_at)"
                    + ")");

    private Migrations() {
    }

    public static List<Migration> all() {
        return List.of(V1_PLAYERS);
    }
}
