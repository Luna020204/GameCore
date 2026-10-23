package com.ourserver.gamecore.database;

import java.util.List;

/**
 * The schema migrations GameCore applies at startup, in version order.
 *
 * <p>Append new migrations to the end with the next version number. Never change or remove
 * one that has been released.
 */
public final class Migrations {

    private Migrations() {
    }

    public static List<Migration> all() {
        // GC-002 provides the migration system only. GC-003 adds the players table as V1.
        return List.of();
    }
}
