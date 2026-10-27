package com.ourserver.gamecore.identity;

import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent.Result;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A login refused while another process holds the database's write lock does not block later logins. */
class PlayerLoginBusyDatabaseTest {

    private static final Logger LOGGER = Logger.getLogger(PlayerLoginBusyDatabaseTest.class.getName());
    private static final UUID STEVE = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

    @TempDir
    Path tempDir;

    private DatabaseManager database;
    private Connection holder;

    @AfterEach
    void cleanUp() throws Exception {
        if (holder != null) {
            holder.close();
        }
        if (database != null) {
            database.close();
        }
    }

    @Test
    void loginRefusedDuringALockSucceedsOnceTheLockIsReleased() throws Exception {
        Path file = tempDir.resolve("gamecore.db");
        database = new DatabaseManager(file, LOGGER);
        database.open().get(30, TimeUnit.SECONDS);
        new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(database).get(30, TimeUnit.SECONDS);
        PlayerAccountService accounts = new PlayerAccountService(database, Clock.systemUTC());
        // Longer than the database's 5 s busy timeout, so the refusal comes from the busy BEGIN itself.
        PlayerLoginHandler handler = new PlayerLoginHandler(accounts, Duration.ofSeconds(15), LOGGER);

        holder = DriverManager.getConnection("jdbc:sqlite:" + file);
        try (PreparedStatement begin = holder.prepareStatement("BEGIN IMMEDIATE")) {
            begin.execute();
        }

        assertEquals(Optional.of(PlayerLoginHandler.REFUSED), handler.admit(Result.ALLOWED, STEVE, "Steve"));
        assertFalse(database.isFailed(), "a busy database must not stay unusable");

        holder.close();
        holder = null;

        assertEquals(Optional.empty(), handler.admit(Result.ALLOWED, STEVE, "Steve"));
        assertTrue(accounts.find(STEVE).get(30, TimeUnit.SECONDS).isPresent());
        assertEquals(0, handler.pendingWork());
    }
}
