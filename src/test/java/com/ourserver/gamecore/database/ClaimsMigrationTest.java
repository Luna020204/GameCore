package com.ourserver.gamecore.database;

import com.ourserver.gamecore.claims.ClaimArea;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The production migration V4 (claims, GC-101) against a real SQLite file. */
class ClaimsMigrationTest {

    private static final Logger LOGGER = Logger.getLogger(ClaimsMigrationTest.class.getName());
    private static final String A = "11111111-1111-4111-8111-111111111111";
    private static final String W = "00000000-0000-4000-8000-000000000001";

    @TempDir
    Path tempDir;

    private DatabaseManager database;

    @BeforeEach
    void open() throws Exception {
        database = new DatabaseManager(tempDir.resolve("gamecore.db"), LOGGER);
        await(database.open());
    }

    @AfterEach
    void close() {
        database.close();
    }

    @Test
    void v4IsAddedAfterV3AndAppliesToAV3Database() throws Exception {
        List<Migration> production = Migrations.all();
        assertEquals(4, production.get(3).version());
        assertEquals("Create claims", production.get(3).description());
        assertEquals(ClaimArea.MAX_COORDINATE, Migrations.MAX_CLAIM_COORDINATE);

        await(new MigrationRunner(production.subList(0, 3), Clock.systemUTC(), LOGGER).migrate(database));
        assertEquals(new MigrationResult(3, 11, List.of(4, 5, 6, 7, 8, 9, 10, 11)),
                await(new MigrationRunner(production, Clock.systemUTC(), LOGGER).migrate(database)));
    }

    @Test
    void v5StoresManagersAndMembersOfExistingClaimsOnly() throws Exception {
        assertEquals(5, Migrations.all().get(4).version());
        assertEquals("Create claim members", Migrations.all().get(4).description());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(database));
        exec("INSERT INTO players VALUES ('" + A + "', 'Alpha', 1, 1)");
        String claim = "11111111-0000-4000-8000-000000000001";
        exec(row(claim, A, 0, 0, 1, 1, 1, 2));
        exec("INSERT INTO claim_members VALUES ('" + claim + "', '" + A + "', 'member', 1)");

        assertRefused("INSERT INTO claim_members VALUES ('" + claim + "', '" + A + "', 'manager', 1)");
        assertRefused("INSERT INTO claim_members VALUES ('11111111-0000-4000-8000-000000000009', '" + A + "', 'member', 1)");
        assertRefused("INSERT INTO claim_members VALUES ('" + claim + "', '22222222-2222-4222-8222-222222222222', 'member', 1)");
        exec("DELETE FROM claim_members");
        assertRefused("INSERT INTO claim_members VALUES ('" + claim + "', '" + A + "', 'owner', 1)");
    }

    @Test
    void theTableKeepsGoodRowsAndRefusesBadOnes() throws Exception {
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(database));
        exec("INSERT INTO players VALUES ('" + A + "', 'Alpha', 1, 1)");
        exec(row("11111111-0000-4000-8000-000000000001", A, -5, -5, 5, 5, 1, 2));

        assertRefused(row("bad-id", A, 0, 0, 1, 1, 1, 2));
        assertRefused(row("11111111-0000-4000-8000-000000000002", "22222222-2222-4222-8222-222222222222", 0, 0, 1, 1, 1, 2));
        assertRefused(row("11111111-0000-4000-8000-000000000003", A, 5, 0, 4, 1, 1, 2));
        assertRefused(row("11111111-0000-4000-8000-000000000004", A, 0, 0, 30_000_001, 1, 1, 2));
        assertRefused(row("11111111-0000-4000-8000-000000000005", A, 0, 0, 1, 1, 5, 5));
    }

    private static String row(String id, String owner, int minX, int minZ, int maxX, int maxZ, long created, long expires) {
        return "INSERT INTO claims VALUES ('" + id + "', '" + owner + "', '" + W + "', " + minX + ", " + minZ + ", "
                + maxX + ", " + maxZ + ", " + created + ", " + expires + ")";
    }

    private void exec(String sql) throws Exception {
        await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.execute();
            }
            return null;
        }));
    }

    private void assertRefused(String sql) {
        assertThrows(ExecutionException.class, () -> exec(sql), sql);
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }
}
