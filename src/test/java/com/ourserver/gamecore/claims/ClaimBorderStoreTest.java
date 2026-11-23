package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** MS-107: the {@code /claim border} choice in {@code player_settings} (V10), on a real migrated SQLite file. */
class ClaimBorderStoreTest {

    private static final Logger LOGGER = Logger.getLogger(ClaimBorderStoreTest.class.getName());
    private static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID NOBODY = UUID.fromString("99999999-9999-4999-8999-999999999999");

    @TempDir
    Path tempDir;

    private DatabaseManager database;

    @BeforeEach
    void open() throws Exception {
        database = openDatabase();
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(database));
        await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("INSERT INTO players VALUES (?, 'alice', 1, 1)")) {
                statement.setString(1, ALICE.toString());
                statement.execute();
            }
            return null;
        }));
    }

    @AfterEach
    void close() {
        database.close();
    }

    @Test
    void offUntilThePlayerChoosesThenTheLastChoiceIsKept() throws Exception {
        assertFalse(load(ALICE));

        save(ALICE, true, 10);
        assertTrue(load(ALICE));
        save(ALICE, false, 20);
        assertFalse(load(ALICE));
        save(ALICE, true, 30);
        assertTrue(load(ALICE));

        assertEquals("1|30", await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT count(*) || '|' || max(updated_at) FROM player_settings");
                 ResultSet row = statement.executeQuery()) {
                row.next();
                return row.getString(1);
            }
        })));
    }

    @Test
    void theChoiceSurvivesARestart() throws Exception {
        save(ALICE, true, 10);
        database.close();

        database = openDatabase();
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(database));

        assertTrue(load(ALICE));
    }

    @Test
    void aPlayerWithoutAnAccountCannotBeSaved() {
        ExecutionException failure = assertThrows(ExecutionException.class, () -> save(NOBODY, true, 10));
        assertInstanceOf(SQLException.class, rootCause(failure));
    }

    @Test
    void theTableAcceptsOnlyZeroOrOne() {
        ExecutionException failure = assertThrows(ExecutionException.class, () -> await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("INSERT INTO player_settings VALUES (?, 2, 1)")) {
                statement.setString(1, ALICE.toString());
                statement.execute();
            }
            return null;
        })));
        assertTrue(rootCause(failure).getMessage().contains("CHECK"), rootCause(failure).getMessage());
    }

    private boolean load(UUID player) throws Exception {
        return await(database.submit(connection -> ClaimBorderStore.load(connection, player)));
    }

    private void save(UUID player, boolean shown, long now) throws Exception {
        await(database.submit(connection -> {
            ClaimBorderStore.save(connection, player, shown, now);
            return null;
        }));
    }

    private DatabaseManager openDatabase() throws Exception {
        DatabaseManager manager = new DatabaseManager(tempDir.resolve("gamecore.db"), LOGGER);
        await(manager.open());
        return manager;
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }
}
