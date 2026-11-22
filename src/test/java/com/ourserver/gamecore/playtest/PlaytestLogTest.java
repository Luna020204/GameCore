package com.ourserver.gamecore.playtest;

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
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GDD 9.5 playtest report on a real, migrated SQLite database. */
class PlaytestLogTest {

    private static final Logger LOGGER = Logger.getLogger(PlaytestLogTest.class.getName());
    private static final long JOIN = 1_700_000_000_000L;
    private static final long MINUTE = 60_000L;
    private static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID WORLD = UUID.fromString("33333333-3333-4333-8333-333333333333");

    @TempDir
    Path folder;

    private DatabaseManager database;

    @BeforeEach
    void open() throws Exception {
        database = new DatabaseManager(folder.resolve("gamecore.db"), LOGGER);
        await(database.open());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(database));
        exec("INSERT INTO players VALUES ('" + ALICE + "', 'Alice', " + JOIN + ", " + JOIN + ")",
                "INSERT INTO players VALUES ('" + BOB + "', 'Bob', " + (JOIN + 5 * MINUTE) + ", " + (JOIN + 5 * MINUTE) + ")",
                "INSERT INTO wallets VALUES ('" + ALICE + "', 0, " + JOIN + ", " + JOIN + ")",
                "INSERT INTO wallets VALUES ('" + BOB + "', 0, " + JOIN + ", " + JOIN + ")");
    }

    @AfterEach
    void close() {
        database.close();
    }

    private PlaytestLog at(long millis) {
        return new PlaytestLog(database, Clock.fixed(Instant.ofEpochMilli(millis), ZoneOffset.UTC));
    }

    @Test
    void aMilestoneKeepsItsFirstTime() throws Exception {
        assertTrue(await(at(JOIN + 10 * MINUTE).reach(ALICE, PlaytestMilestone.CONDENSED_BONE_MEAL)));
        assertFalse(await(at(JOIN + 50 * MINUTE).reach(ALICE, PlaytestMilestone.CONDENSED_BONE_MEAL)));

        PlaytestRow alice = await(at(0).report()).getFirst();
        assertEquals(OptionalLong.of(10 * MINUTE), alice.elapsed(PlaytestMilestone.CONDENSED_BONE_MEAL));
    }

    @Test
    void milestonesFromOtherTablesUseTheirEarliestRow() throws Exception {
        exec(claim(JOIN + 4 * MINUTE), claim(JOIN + 90 * MINUTE),
                mint("a", ALICE, "market.sell", JOIN + 20 * MINUTE),
                mint("b", ALICE, "market.sell", JOIN + 30 * MINUTE),
                mint("c", ALICE, "terminal.sell", JOIN + 70 * MINUTE),
                mint("d", ALICE, "admin.grant", JOIN + MINUTE),
                "INSERT INTO ledger_entries (transaction_id, type, from_uuid, amount_minor, reason, from_balance_after,"
                        + " created_at) VALUES ('e', 'SINK', '" + ALICE + "', 1, 'claim.renewal', 0, " + (JOIN + 120 * MINUTE) + ")");
        await(at(JOIN + 40 * MINUTE).reach(ALICE, PlaytestMilestone.TERMINAL_CRAFTED));
        await(at(JOIN + 45 * MINUTE).reach(ALICE, PlaytestMilestone.TERMINAL_PLACED));

        PlaytestRow alice = await(at(0).report()).getFirst();

        assertEquals(Map.of(
                PlaytestMilestone.FIRST_CLAIM, JOIN + 4 * MINUTE,
                PlaytestMilestone.MANUAL_SALE, JOIN + 20 * MINUTE,
                PlaytestMilestone.TERMINAL_CRAFTED, JOIN + 40 * MINUTE,
                PlaytestMilestone.TERMINAL_PLACED, JOIN + 45 * MINUTE,
                PlaytestMilestone.AUTO_SALE, JOIN + 70 * MINUTE,
                PlaytestMilestone.CLAIM_RENEWAL, JOIN + 120 * MINUTE), alice.reached());
    }

    @Test
    void everyPlayerIsListedByFirstJoinEvenWithNothingReached() throws Exception {
        await(at(JOIN + 9 * MINUTE).reach(BOB, PlaytestMilestone.TERMINAL_PLACED));

        List<PlaytestRow> report = await(at(0).report());

        assertEquals(List.of("Alice", "Bob"), report.stream().map(PlaytestRow::name).toList());
        assertEquals(Map.of(), report.get(0).reached());
        assertEquals(OptionalLong.of(4 * MINUTE), report.get(1).elapsed(PlaytestMilestone.TERMINAL_PLACED));
    }

    @Test
    void derivedMilestonesCannotBeRecorded() {
        assertThrows(IllegalArgumentException.class, () -> at(0).reach(ALICE, PlaytestMilestone.FIRST_CLAIM));
    }

    @Test
    void theReportSurvivesARestart() throws Exception {
        await(at(JOIN + 10 * MINUTE).reach(ALICE, PlaytestMilestone.CONDENSED_BONE_MEAL));
        database.close();
        database = new DatabaseManager(folder.resolve("gamecore.db"), LOGGER);
        await(database.open());

        assertEquals(OptionalLong.of(10 * MINUTE),
                await(at(0).report()).getFirst().elapsed(PlaytestMilestone.CONDENSED_BONE_MEAL));
    }

    private static String claim(long createdAt) {
        return "INSERT INTO claims VALUES ('" + UUID.randomUUID() + "', '" + ALICE + "', '" + WORLD + "', 0, 0, 9, 9, "
                + createdAt + ", " + (createdAt + 1_000_000) + ")";
    }

    private static String mint(String id, UUID to, String reason, long at) {
        return "INSERT INTO ledger_entries (transaction_id, type, to_uuid, amount_minor, reason, to_balance_after,"
                + " created_at) VALUES ('" + id + "', 'MINT', '" + to + "', 1, '" + reason + "', 1, " + at + ")";
    }

    private void exec(String... sql) throws Exception {
        await(database.submit(connection -> {
            for (String line : sql) {
                try (PreparedStatement statement = connection.prepareStatement(line)) {
                    statement.executeUpdate();
                }
            }
            return null;
        }));
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }
}
