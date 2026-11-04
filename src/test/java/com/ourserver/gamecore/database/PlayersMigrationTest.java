package com.ourserver.gamecore.database;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The production migration V1 (players) against a real SQLite file. */
class PlayersMigrationTest {

    private static final Logger LOGGER = Logger.getLogger(PlayersMigrationTest.class.getName());
    private static final long WAIT_SECONDS = 10;
    private static final Instant NOW = Instant.parse("2026-10-22T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String VALID_UUID = "123e4567-e89b-12d3-a456-426614174000";
    // V1 on its own: later production migrations are tested in their own classes.
    private static final List<Migration> V1_ONLY = List.of(Migrations.V1_PLAYERS);

    @TempDir
    Path tempDir;

    private Path file;
    private DatabaseManager database;

    @BeforeEach
    void openDatabase() throws Exception {
        file = tempDir.resolve("gamecore.db");
        database = new DatabaseManager(file, LOGGER);
        await(database.open());
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    // --- applying V1 ---

    @Test
    void newDatabaseAppliesV1AndRecordsVersionOne() throws Exception {
        MigrationResult result = migrate();

        assertEquals(new MigrationResult(0, 1, List.of(1)), result);
        assertEquals(List.of("1|Create players table|" + NOW.toEpochMilli()),
                queryStrings("SELECT version || '|' || description || '|' || applied_at FROM schema_version"));
        assertEquals(List.of("first_seen_at", "last_known_name", "last_seen_at", "player_uuid"),
                queryStrings("SELECT name FROM pragma_table_info('players') ORDER BY name"));
    }

    @Test
    void restartDoesNotRunV1Again() throws Exception {
        migrate();
        insert(VALID_UUID, "Steve", 1000, 2000);
        database.close();

        database = new DatabaseManager(file, LOGGER);
        await(database.open());
        MigrationResult second = migrate();

        assertEquals(new MigrationResult(1, 1, List.of()), second);
        assertEquals(List.of("1"), queryStrings("SELECT count(*) FROM schema_version"));
        assertEquals(List.of(VALID_UUID + "|Steve|1000|2000"), playerRows());
    }

    @Test
    void playerUuidIsThePrimaryKey() throws Exception {
        migrate();

        assertEquals(List.of("player_uuid"),
                queryStrings("SELECT name FROM pragma_table_info('players') WHERE pk = 1"));
    }

    // --- upgrading a database GC-002 created (version 0) ---

    @Test
    void gc002DatabaseIsUpgradedToV1AndKeepsItsVersionTable() throws Exception {
        createGc002Database();
        String versionTable = schemaVersionDefinition();
        restart();

        MigrationResult result = migrate();

        assertEquals(new MigrationResult(0, 1, List.of(1)), result);
        assertEquals(versionTable, schemaVersionDefinition());
        assertEquals(List.of("table|players", "table|schema_version"), schemaObjects());
        assertEquals(List.of("1|Create players table|" + NOW.toEpochMilli()), versionRows());
    }

    @Test
    void upgradedGc002DatabaseDoesNotRunV1AgainAfterRestart() throws Exception {
        createGc002Database();
        restart();
        migrate();
        insert(VALID_UUID, "Steve", 1000, 2000);
        restart();

        MigrationResult again = migrate();

        assertEquals(new MigrationResult(1, 1, List.of()), again);
        assertEquals(List.of("1|Create players table|" + NOW.toEpochMilli()), versionRows());
        assertEquals(List.of(VALID_UUID + "|Steve|1000|2000"), playerRows());
    }

    @Test
    void failedV1LeavesTheGc002SchemaAndHistoryUnchanged() throws Exception {
        createGc002Database();
        // Something already named "players" makes V1's CREATE TABLE fail. A view is used because the
        // runner's own check only refuses unexpected tables, so V1 itself gets to run and fail.
        await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("CREATE VIEW players AS SELECT 1 AS x")) {
                return statement.execute();
            }
        }));
        String versionTable = schemaVersionDefinition();
        List<String> objectsBefore = schemaObjects();
        restart();

        Throwable failure = failureOf(new MigrationRunner(V1_ONLY, CLOCK, LOGGER).migrate(database));

        assertInstanceOf(MigrationException.class, failure);
        assertTrue(failure.getMessage().startsWith("Migration V1 (Create players table) failed and was rolled back"),
                failure.getMessage());
        SQLException cause = assertInstanceOf(SQLException.class, failure.getCause());
        assertTrue(cause.getMessage().contains("already exists"), cause.getMessage());
        assertEquals(List.of("table|schema_version", "view|players"), objectsBefore);
        assertEquals(objectsBefore, schemaObjects());
        assertEquals(versionTable, schemaVersionDefinition());
        assertEquals(List.of(), versionRows());

        // Once the obstacle is gone, the next start applies V1 from the beginning.
        await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("DROP VIEW players")) {
                return statement.execute();
            }
        }));
        restart();
        assertEquals(new MigrationResult(0, 1, List.of(1)), migrate());
        assertEquals(List.of("1|Create players table|" + NOW.toEpochMilli()), versionRows());
    }

    // --- constraints ---

    @Test
    void duplicateUuidIsRefusedByTheDatabase() throws Exception {
        migrate();
        insert(VALID_UUID, "Steve", 1000, 1000);

        assertConstraintFailure(insertFuture(VALID_UUID, "Alex", 2000, 2000));
        assertEquals(List.of(VALID_UUID + "|Steve|1000|1000"), playerRows());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "00000000-0000-0000-0000-000000000000", // nil
            "ffffffff-ffff-ffff-ffff-ffffffffffff", // max
            "c232ab00-9414-11ec-b3c8-9f6bdeced846", // version 1
            "0e5e3a4a-1c6b-3f5e-8f6b-5e3a4a1c6b3f", // version 3
            "069a79f4-44e9-4726-a5be-fca90e38aaf5", // version 4
            "01890a5d-ac96-774b-bcce-b302099a8057", // version 7
            "00000000-0000-0000-0009-01f2e3d4c5b6", // Floodgate-style, variant 0
            "a1b2c3d4-e5f6-0789-cabc-def012345678", // version 0, variant 110 (Microsoft)
            "a1b2c3d4-e5f6-f789-eabc-def012345678"  // version 15, variant 111 (reserved)
    })
    void anyUuidVersionAndVariantIsAccepted(String uuid) throws Exception {
        migrate();

        insert(uuid, "Steve", 1000, 1000);

        assertEquals(uuid, UUID.fromString(uuid).toString());
        assertEquals(List.of(uuid + "|Steve|1000|1000"), playerRows());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "123E4567-E89B-12D3-A456-426614174000",   // upper case
            "123e4567-e89b-12d3-a456-42661417400A",   // one upper-case digit
            "123e4567e89b12d3a456426614174000",       // no hyphens
            "{123e4567-e89b-12d3-a456-426614174000}", // braces
            "123e4567-e89b-12d3-a456-4266141740000",  // 37 characters
            "123e4567-e89b-12d3-a456-42661417400",    // 35 characters
            "123e456-7e89b-12d3-a456-426614174000",   // hyphen in the wrong place
            "123e4567-e89b-12d3-a456_426614174000",   // underscore instead of hyphen
            "123e4567-e89b-12d3-a456-42661417400g",   // non-hex digit
            " 23e4567-e89b-12d3-a456-426614174000",   // leading space
            "123e4567-e89b-12d3-a456-42661417400 ",   // trailing space
            "1-1-1-1-1",                              // short groups
            ""
    })
    void malformedUuidTextIsRefusedByTheDatabase(String uuid) throws Exception {
        migrate();

        assertConstraintFailure(insertFuture(uuid, "Steve", 1000, 1000));
        assertEquals(List.of(), playerRows());
    }

    @Test
    void uuidStoredAsBlobOrNumberIsRefused() throws Exception {
        migrate();

        assertConstraintFailure(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO players VALUES (?, 'Steve', 1000, 1000)")) {
                statement.setBytes(1, VALID_UUID.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                return statement.executeUpdate();
            }
        }));
        assertConstraintFailure(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO players VALUES (12345, 'Steve', 1000, 1000)")) {
                return statement.executeUpdate();
            }
        }));
        assertEquals(List.of(), playerRows());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   "})
    void blankNameIsRefusedByTheDatabase(String name) throws Exception {
        migrate();

        assertConstraintFailure(insertFuture(VALID_UUID, name, 1000, 1000));
    }

    @Test
    void nameLongerThan64CharactersIsRefusedByTheDatabase() throws Exception {
        migrate();

        insert(VALID_UUID, "a".repeat(64), 1000, 1000);
        assertConstraintFailure(insertFuture("00000000-0000-0000-0000-000000000001", "a".repeat(65), 1000, 1000));
    }

    @Test
    void nullColumnsAreRefused() throws Exception {
        migrate();

        assertConstraintFailure(insertFuture(VALID_UUID, null, 1000, 1000));
        assertConstraintFailure(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO players VALUES (?, 'Steve', NULL, 1000)")) {
                statement.setString(1, VALID_UUID);
                return statement.executeUpdate();
            }
        }));
    }

    @Test
    void lastSeenBeforeFirstSeenIsRefused() throws Exception {
        migrate();

        assertConstraintFailure(insertFuture(VALID_UUID, "Steve", 2000, 1999));
        insert(VALID_UUID, "Steve", 2000, 2000);
        assertConstraintFailure(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE players SET last_seen_at = 1999 WHERE player_uuid = ?")) {
                statement.setString(1, VALID_UUID);
                return statement.executeUpdate();
            }
        }));
    }

    @Test
    void nonIntegerTimesAreRefused() throws Exception {
        migrate();

        assertConstraintFailure(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO players VALUES (?, 'Steve', 1000.5, 2000)")) {
                statement.setString(1, VALID_UUID);
                return statement.executeUpdate();
            }
        }));
        assertConstraintFailure(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO players VALUES (?, 'Steve', 1000, 'later')")) {
                statement.setString(1, VALID_UUID);
                return statement.executeUpdate();
            }
        }));
    }

    // --- helpers ---

    // What GC-002 shipped: the runner with an empty production list, which leaves an empty
    // schema_version table at version 0.
    private void createGc002Database() throws Exception {
        MigrationResult gc002 = await(new MigrationRunner(List.of(), CLOCK, LOGGER).migrate(database));
        assertEquals(new MigrationResult(0, 0, List.of()), gc002);
        assertEquals(List.of("table|schema_version"), schemaObjects());
    }

    private void restart() throws Exception {
        database.close();
        database = new DatabaseManager(file, LOGGER);
        await(database.open());
    }

    private String schemaVersionDefinition() throws Exception {
        return queryStrings("SELECT sql FROM sqlite_master WHERE name = 'schema_version'").get(0);
    }

    private List<String> schemaObjects() throws Exception {
        return queryStrings("SELECT type || '|' || name FROM sqlite_master"
                + " WHERE name NOT LIKE 'sqlite\\_%' ESCAPE '\\' ORDER BY type, name");
    }

    private List<String> versionRows() throws Exception {
        return queryStrings("SELECT version || '|' || description || '|' || applied_at FROM schema_version"
                + " ORDER BY version");
    }

    private MigrationResult migrate() throws Exception {
        return await(new MigrationRunner(V1_ONLY, CLOCK, LOGGER).migrate(database));
    }

    private void insert(String uuid, String name, long firstSeenAt, long lastSeenAt) throws Exception {
        assertEquals(1, await(insertFuture(uuid, name, firstSeenAt, lastSeenAt)));
    }

    private CompletableFuture<Integer> insertFuture(String uuid, String name, long firstSeenAt, long lastSeenAt) {
        return database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO players (player_uuid, last_known_name, first_seen_at, last_seen_at)"
                            + " VALUES (?, ?, ?, ?)")) {
                statement.setString(1, uuid);
                statement.setString(2, name);
                statement.setLong(3, firstSeenAt);
                statement.setLong(4, lastSeenAt);
                return statement.executeUpdate();
            }
        });
    }

    private List<String> playerRows() throws Exception {
        return queryStrings("SELECT player_uuid || '|' || last_known_name || '|' || first_seen_at || '|' || last_seen_at"
                + " FROM players ORDER BY player_uuid");
    }

    private List<String> queryStrings(String sql) throws Exception {
        return await(database.submit(connection -> {
            List<String> values = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql);
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    values.add(result.getString(1));
                }
            }
            return values;
        }));
    }

    private static void assertConstraintFailure(CompletableFuture<?> future) {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> future.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertInstanceOf(DatabaseException.class, e.getCause());
        SQLException sql = assertInstanceOf(SQLException.class, e.getCause().getCause());
        assertTrue(sql.getMessage().contains("constraint failed"), sql.getMessage());
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static Throwable failureOf(CompletableFuture<?> future) {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> future.get(WAIT_SECONDS, TimeUnit.SECONDS));
        return e.getCause();
    }
}
