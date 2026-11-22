package com.ourserver.gamecore.admin;

import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The admin event log on a real, migrated SQLite database. */
class AdminAuditTest {

    private static final Logger LOGGER = Logger.getLogger(AdminAuditTest.class.getName());
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(1_700_000_000_000L), ZoneOffset.UTC);
    private static final UUID ADMIN = UUID.fromString("3f2a9c1e-7d4b-4e8a-b5c6-1a2b3c4d5e6f");

    @TempDir
    Path folder;

    private DatabaseManager database;
    private AdminAudit audit;

    @BeforeEach
    void open() throws Exception {
        database = openDatabase();
        audit = new AdminAudit(database, CLOCK);
    }

    @AfterEach
    void close() {
        database.close();
    }

    private DatabaseManager openDatabase() throws Exception {
        DatabaseManager db = new DatabaseManager(folder.resolve("gamecore.db"), LOGGER);
        await(db.open());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(db));
        return db;
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    @Test
    void recordStoresTheEventWithAnIdAndTime() throws Exception {
        AdminEvent event = await(audit.record(ADMIN, "wallet.grant", "granted 10.00 to Steve"));
        assertTrue(event.id() > 0);
        assertEquals(CLOCK.millis(), event.createdAt());
        assertEquals(List.of(event), await(audit.recent(10)));
    }

    @Test
    void consoleIsStoredAsNoActor() throws Exception {
        AdminEvent event = await(audit.record(null, "autosell.stop", ""));
        assertNull(await(audit.recent(1)).getFirst().actor());
        assertEquals("console", event.actorText());
    }

    @Test
    void recentListsNewestFirst() throws Exception {
        await(audit.record(ADMIN, "a.one", ""));
        await(audit.record(ADMIN, "a.two", ""));
        await(audit.record(ADMIN, "a.three", ""));
        assertEquals(List.of("a.three", "a.two"), await(audit.recent(2)).stream().map(AdminEvent::action).toList());
    }

    @Test
    void autoSellIsRunningUntilStopped() throws Exception {
        assertFalse(await(audit.autoSellStopped()));
        await(audit.record(ADMIN, AdminAudit.AUTOSELL_STOP, ""));
        assertTrue(await(audit.autoSellStopped()));
        await(audit.record(ADMIN, "wallet.grant", "unrelated"));
        assertTrue(await(audit.autoSellStopped()));
        await(audit.record(null, AdminAudit.AUTOSELL_RESUME, ""));
        assertFalse(await(audit.autoSellStopped()));
    }

    @Test
    void stopSurvivesARestart() throws Exception {
        await(audit.record(ADMIN, AdminAudit.AUTOSELL_STOP, ""));
        database.close();
        database = openDatabase();
        assertTrue(await(new AdminAudit(database, CLOCK).autoSellStopped()));
    }

    @Test
    void eventsCannotBeChangedOrDeleted() throws Exception {
        await(audit.record(ADMIN, "wallet.reset", "x"));
        for (String sql : List.of("UPDATE admin_events SET detail = 'y'", "DELETE FROM admin_events")) {
            ExecutionException failure = assertThrows(ExecutionException.class, () -> await(database.submit(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    return statement.executeUpdate();
                }
            })));
            assertTrue(messages(failure).contains("admin events are immutable"), sql + ": " + messages(failure));
        }
    }

    private static String messages(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) {
            text.append(t.getMessage()).append(" | ");
        }
        return text.toString();
    }

    @Test
    void rejectsBadActionsAndLongDetail() {
        assertThrows(IllegalArgumentException.class, () -> new AdminEvent(0, null, "NoDot", "", 0));
        assertThrows(IllegalArgumentException.class, () -> new AdminEvent(0, null, "Upper.Case", "", 0));
        assertThrows(IllegalArgumentException.class, () -> new AdminEvent(0, null, "a.b", "x".repeat(1001), 0));
        assertThrows(IllegalArgumentException.class, () -> audit.recent(0));
    }
}
