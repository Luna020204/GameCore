package com.ourserver.gamecore.identity;

import com.ourserver.gamecore.database.DatabaseException;
import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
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

class SqlitePlayerRepositoryTest {

    private static final Logger LOGGER = Logger.getLogger(SqlitePlayerRepositoryTest.class.getName());
    private static final long WAIT_SECONDS = 30;
    private static final UUID STEVE = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final UUID ALEX = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");

    @TempDir
    Path tempDir;

    private Path file;
    private DatabaseManager database;
    private final SqlitePlayerRepository players = new SqlitePlayerRepository();

    @BeforeEach
    void openDatabase() throws Exception {
        file = tempDir.resolve("gamecore.db");
        database = openMigrated();
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    // --- find, insertIfAbsent ---

    @Test
    void unknownUuidIsEmpty() throws Exception {
        assertEquals(Optional.empty(), await(database.submit(c -> players.find(c, STEVE))));
    }

    @Test
    void newAccountIsInsertedAndFound() throws Exception {
        PlayerAccount steve = PlayerAccount.firstSeen(STEVE, "Steve", 1000);

        assertTrue(flag(database.submit(c -> players.insertIfAbsent(c, steve))));

        assertEquals(Optional.of(steve), await(database.submit(c -> players.find(c, STEVE))));
        assertEquals(List.of("123e4567-e89b-12d3-a456-426614174000|Steve|1000|1000"), rows());
    }

    @Test
    void existingUuidIsNotInsertedAgainAndKeepsItsFields() throws Exception {
        await(database.submit(c -> players.insertIfAbsent(c, PlayerAccount.firstSeen(STEVE, "Steve", 1000))));

        boolean inserted = await(database.submit(c -> players.insertIfAbsent(c,
                PlayerAccount.firstSeen(STEVE, "Imposter", 5000))));

        assertFalse(inserted);
        assertEquals(List.of(STEVE + "|Steve|1000|1000"), rows());
    }

    @Test
    void accountsAreKeptApartByUuid() throws Exception {
        await(database.submit(c -> players.insertIfAbsent(c, PlayerAccount.firstSeen(STEVE, "Steve", 1000))));
        // Another player may later use a name an older account still shows.
        await(database.submit(c -> players.insertIfAbsent(c, PlayerAccount.firstSeen(ALEX, "Steve", 2000))));

        assertEquals("Steve", await(database.submit(c -> players.find(c, STEVE))).orElseThrow().lastKnownName());
        assertEquals(2000, await(database.submit(c -> players.find(c, ALEX))).orElseThrow().firstSeenAt());
        assertEquals(2, rows().size());
    }

    @Test
    void nonAsciiNameOf64CharactersIsStored() throws Exception {
        String name = "😀".repeat(64);

        await(database.submit(c -> players.insertIfAbsent(c, PlayerAccount.firstSeen(STEVE, name, 1000))));

        assertEquals(name, await(database.submit(c -> players.find(c, STEVE))).orElseThrow().lastKnownName());
    }

    // --- recordSeen ---

    @Test
    void recordSeenUpdatesNameAndLastSeenButNotFirstSeen() throws Exception {
        await(database.submit(c -> players.insertIfAbsent(c, PlayerAccount.firstSeen(STEVE, "Steve", 1000))));

        assertTrue(flag(database.submit(c -> players.recordSeen(c, STEVE, "Steve_Renamed", 5000))));

        assertEquals(Optional.of(new PlayerAccount(STEVE, "Steve_Renamed", 1000, 5000)),
                await(database.submit(c -> players.find(c, STEVE))));
    }

    @Test
    void firstSeenNeverChangesOverManyLogins() throws Exception {
        await(database.submit(c -> players.insertIfAbsent(c, PlayerAccount.firstSeen(STEVE, "Steve", 1000))));

        for (int i = 1; i <= 20; i++) {
            long seenAt = 1000 + i * 100L;
            String name = "Steve" + i;
            await(database.submit(c -> players.recordSeen(c, STEVE, name, seenAt)));
            // insertIfAbsent with a later first-seen time must not overwrite it either
            await(database.submit(c -> players.insertIfAbsent(c, PlayerAccount.firstSeen(STEVE, name, seenAt))));
        }

        PlayerAccount account = await(database.submit(c -> players.find(c, STEVE))).orElseThrow();
        assertEquals(new PlayerAccount(STEVE, "Steve20", 1000, 3000), account);
    }

    @Test
    void lastSeenOnlyMovesForward() throws Exception {
        await(database.submit(c -> players.insertIfAbsent(c, PlayerAccount.firstSeen(STEVE, "Steve", 1000))));
        await(database.submit(c -> players.recordSeen(c, STEVE, "Newer", 5000)));

        // An older time (clock moved back) changes neither the time nor the name.
        assertTrue(flag(database.submit(c -> players.recordSeen(c, STEVE, "Older", 4000))));
        assertEquals(new PlayerAccount(STEVE, "Newer", 1000, 5000),
                await(database.submit(c -> players.find(c, STEVE))).orElseThrow());

        // A time before first_seen_at cannot break the table constraint either.
        assertTrue(flag(database.submit(c -> players.recordSeen(c, STEVE, "Ancient", 10))));
        assertEquals(new PlayerAccount(STEVE, "Newer", 1000, 5000),
                await(database.submit(c -> players.find(c, STEVE))).orElseThrow());

        // The same time updates the name.
        await(database.submit(c -> players.recordSeen(c, STEVE, "SameTime", 5000)));
        assertEquals(new PlayerAccount(STEVE, "SameTime", 1000, 5000),
                await(database.submit(c -> players.find(c, STEVE))).orElseThrow());
    }

    @Test
    void recordSeenForUnknownUuidChangesNothing() throws Exception {
        assertFalse(flag(database.submit(c -> players.recordSeen(c, STEVE, "Steve", 1000))));
        assertEquals(List.of(), rows());
    }

    @Test
    void recordSeenRefusesAnInvalidNameBeforeTouchingTheDatabase() throws Exception {
        await(database.submit(c -> players.insertIfAbsent(c, PlayerAccount.firstSeen(STEVE, "Steve", 1000))));

        Throwable failure = failureOf(database.submit(c -> players.recordSeen(c, STEVE, " ", 2000)));

        assertInstanceOf(IllegalArgumentException.class, failure);
        assertEquals(List.of(STEVE + "|Steve|1000|1000"), rows());
    }

    // --- transactions, concurrency, restart ---

    @Test
    void repositoryWritesFollowTheCallersTransaction() throws Exception {
        CompletableFuture<Object> failed = database.inTransaction(c -> {
            players.insertIfAbsent(c, PlayerAccount.firstSeen(STEVE, "Steve", 1000));
            throw new IllegalStateException("caller gives up");
        });

        assertInstanceOf(IllegalStateException.class, failureOf(failed));
        assertEquals(List.of(), rows());
    }

    @Test
    void concurrentRegistrationOfTheSameUuidCreatesOneAccount() throws Exception {
        // Two managers are two SQLite connections, like two processes; each registers the same
        // UUID many times, insert then update, in its own transaction.
        DatabaseManager other = new DatabaseManager(file, LOGGER);
        await(other.open());
        try {
            List<CompletableFuture<Boolean>> created = new ArrayList<>();
            for (int i = 0; i < 25; i++) {
                for (DatabaseManager manager : List.of(database, other)) {
                    long seenAt = 1000 + i;
                    String name = "Steve" + i;
                    created.add(manager.inTransaction(c -> {
                        boolean inserted = players.insertIfAbsent(c, PlayerAccount.firstSeen(STEVE, name, seenAt));
                        if (!inserted) {
                            players.recordSeen(c, STEVE, name, seenAt);
                        }
                        return inserted;
                    }));
                }
            }

            int createdCount = 0;
            for (CompletableFuture<Boolean> future : created) {
                if (await(future)) {
                    createdCount++;
                }
            }
            assertEquals(1, createdCount);
            assertEquals(1, rows().size());
            PlayerAccount account = await(database.submit(c -> players.find(c, STEVE))).orElseThrow();
            assertEquals(1024, account.lastSeenAt());
            assertEquals("Steve24", account.lastKnownName());
            // Each manager runs its tasks in order, so whichever inserted first used i = 0.
            assertEquals(1000, account.firstSeenAt());
        } finally {
            other.close();
        }
    }

    @Test
    void accountsSurviveARestart() throws Exception {
        await(database.submit(c -> players.insertIfAbsent(c, PlayerAccount.firstSeen(STEVE, "Steve", 1000))));
        await(database.submit(c -> players.recordSeen(c, STEVE, "Steve2", 2000)));
        database.close();

        database = openMigrated();

        assertEquals(Optional.of(new PlayerAccount(STEVE, "Steve2", 1000, 2000)),
                await(database.submit(c -> players.find(c, STEVE))));
    }

    // --- corrupt rows (isolated test database only) ---
    //
    // find() matches the exact canonical UUID text: no matching row is empty, a matching row with
    // a corrupt field is an error. Rows whose UUID text itself is corrupt are only caught by
    // readAccount() when some query selects them; find() never selects them.

    @Test
    void readAccountRefusesNonCanonicalUuidText() throws Exception {
        String stored = STEVE.toString().toUpperCase(Locale.ROOT);
        insertBypassingChecks(stored, "Steve", "1000", "1000");

        assertCorruptRow(failureOf(database.submit(c -> readOnlyRow(c, stored))));
    }

    @Test
    void readAccountRefusesUnparsableUuidText() throws Exception {
        insertBypassingChecks("not-a-uuid", "Steve", "1000", "1000");

        assertCorruptRow(failureOf(database.submit(c -> readOnlyRow(c, "not-a-uuid"))));
    }

    @Test
    void findDoesNotMatchARowWhoseUuidTextIsNotCanonical() throws Exception {
        // Documents the limit: the corrupt row exists, but find() does not see it and reports nothing.
        insertBypassingChecks(STEVE.toString().toUpperCase(Locale.ROOT), "Steve", "1000", "1000");

        assertEquals(Optional.empty(), await(database.submit(c -> players.find(c, STEVE))));
        assertEquals(1, rows().size());
    }

    @Test
    void findThrowsWhenTheMatchedRowHasCorruptFields() throws Exception {
        insertBypassingChecks(STEVE.toString(), "", "1000", "1000");
        UUID textTime = UUID.fromString("00000000-0000-0000-0000-000000000002");
        insertBypassingChecks(textTime.toString(), "Steve", "'soon'", "1000");
        UUID reversed = UUID.fromString("00000000-0000-0000-0000-000000000003");
        insertBypassingChecks(reversed.toString(), "Steve", "2000", "1000");

        for (UUID id : List.of(STEVE, textTime, reversed)) {
            assertCorruptRow(failureOf(database.submit(c -> players.find(c, id))));
        }
    }

    // --- helpers ---

    private DatabaseManager openMigrated() throws Exception {
        DatabaseManager manager = new DatabaseManager(file, LOGGER);
        await(manager.open());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(manager));
        return manager;
    }

    // Writes a row the table constraints refuse, through a separate plain connection to this
    // test's temporary file. Never do this against a server database.
    private void insertBypassingChecks(String uuid, String name, String firstSeenSql, String lastSeenSql)
            throws Exception {
        assertTrue(file.startsWith(tempDir));
        try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + file);
             Statement pragma = raw.createStatement()) {
            pragma.execute("PRAGMA ignore_check_constraints = ON");
            try (PreparedStatement insert = raw.prepareStatement("INSERT INTO players VALUES (?, ?, "
                    + firstSeenSql + ", " + lastSeenSql + ")")) {
                insert.setString(1, uuid);
                insert.setString(2, name);
                insert.executeUpdate();
            }
        }
    }

    private static PlayerAccount readOnlyRow(Connection connection, String storedUuid) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                SqlitePlayerRepository.SELECT_COLUMNS + " WHERE player_uuid = ?")) {
            statement.setString(1, storedUuid);
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                return SqlitePlayerRepository.readAccount(result);
            }
        }
    }

    private static void assertCorruptRow(Throwable failure) {
        assertInstanceOf(DatabaseException.class, failure);
        SQLException cause = assertInstanceOf(SQLException.class, failure.getCause());
        assertTrue(cause.getMessage().startsWith("Corrupt players row"), cause.getMessage());
    }

    private List<String> rows() throws Exception {
        return await(database.submit(c -> {
            List<String> values = new ArrayList<>();
            try (PreparedStatement statement = c.prepareStatement(
                    "SELECT player_uuid || '|' || last_known_name || '|' || first_seen_at || '|' || last_seen_at"
                            + " FROM players ORDER BY player_uuid");
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    values.add(result.getString(1));
                }
            }
            return values;
        }));
    }

    private static boolean flag(CompletableFuture<Boolean> future) throws Exception {
        return await(future);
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
