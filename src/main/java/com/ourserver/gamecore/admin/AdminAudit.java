package com.ourserver.gamecore.admin;

import com.ourserver.gamecore.database.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The admin event log (GDD 6.2), table {@code admin_events}. Events are append-only: the table's
 * triggers refuse updates and deletes. All work runs on the database thread.
 */
public final class AdminAudit {

    /** Action of the emergency auto-sell stop. */
    public static final String AUTOSELL_STOP = "autosell.stop";
    /** Action that lifts the emergency auto-sell stop. */
    public static final String AUTOSELL_RESUME = "autosell.resume";

    private final DatabaseManager database;
    private final Clock clock;

    public AdminAudit(DatabaseManager database, Clock clock) {
        this.database = Objects.requireNonNull(database, "database");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Stores an event now and returns it with its id. */
    public CompletableFuture<AdminEvent> record(UUID actor, String action, String detail) {
        AdminEvent event = new AdminEvent(0, actor, action, detail, clock.millis());
        return database.submit(connection -> insert(connection, event));
    }

    /** The newest events first, at most {@code limit}. */
    public CompletableFuture<List<AdminEvent>> recent(int limit) {
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("limit must be 1-100: " + limit);
        }
        return database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT event_id, actor_uuid, action, detail, created_at FROM admin_events"
                            + " ORDER BY event_id DESC LIMIT ?")) {
                statement.setInt(1, limit);
                return readAll(statement);
            }
        });
    }

    /**
     * Whether the emergency auto-sell stop is on: true when the latest stop or resume event is a
     * stop. Read once at startup, so a stop survives a restart.
     */
    public CompletableFuture<Boolean> autoSellStopped() {
        return database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT event_id, actor_uuid, action, detail, created_at FROM admin_events"
                            + " WHERE action IN (?, ?) ORDER BY event_id DESC LIMIT 1")) {
                statement.setString(1, AUTOSELL_STOP);
                statement.setString(2, AUTOSELL_RESUME);
                Optional<AdminEvent> latest = readAll(statement).stream().findFirst();
                return latest.map(event -> event.action().equals(AUTOSELL_STOP)).orElse(false);
            }
        });
    }

    static AdminEvent insert(Connection connection, AdminEvent event) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO admin_events (actor_uuid, action, detail, created_at) VALUES (?, ?, ?, ?)"
                        + " RETURNING event_id")) {
            statement.setString(1, event.actor() == null ? null : event.actor().toString());
            statement.setString(2, event.action());
            statement.setString(3, event.detail());
            statement.setLong(4, event.createdAt());
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return new AdminEvent(rows.getLong(1), event.actor(), event.action(), event.detail(), event.createdAt());
            }
        }
    }

    private static List<AdminEvent> readAll(PreparedStatement statement) throws SQLException {
        List<AdminEvent> events = new ArrayList<>();
        try (ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                String actor = rows.getString(2);
                events.add(new AdminEvent(rows.getLong(1), actor == null ? null : UUID.fromString(actor),
                        rows.getString(3), rows.getString(4), rows.getLong(5)));
            }
        }
        return events;
    }
}
