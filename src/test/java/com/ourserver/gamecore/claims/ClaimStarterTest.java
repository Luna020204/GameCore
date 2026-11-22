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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GC-105: the free starter claim voucher (GDD 2.3). */
class ClaimStarterTest {

    private static final Logger LOGGER = Logger.getLogger(ClaimStarterTest.class.getName());
    private static final Instant NOW = Instant.parse("2026-11-21T12:00:00Z");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-4222-8222-222222222222");

    @TempDir
    Path tempDir;

    private DatabaseManager database;

    @BeforeEach
    void open() throws Exception {
        database = new DatabaseManager(tempDir.resolve("gamecore.db"), LOGGER);
        await(database.open());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(database));
        for (UUID player : List.of(ALICE, BOB)) {
            exec("INSERT INTO players VALUES ('" + player + "', 'p" + player.toString().substring(0, 4) + "', 1, 1)");
        }
    }

    @AfterEach
    void close() {
        database.close();
    }

    @Test
    void aStarterClaimIsFreeLastsSevenDaysAndCanBe1024Blocks() throws Exception {
        ClaimService service = service(NOW);

        Claim claim = created(service.useStarter(ALICE, ClaimArea.between(WORLD, 0, 0, 31, 31)));

        assertEquals(1_024, claim.area().area());
        assertEquals(NOW.plus(Duration.ofDays(7)).toEpochMilli(), claim.expiresAt());
        assertTrue(await(service.starterUsed(ALICE)));
        assertFalse(await(service.starterUsed(BOB)));
        assertEquals(claim, service.index().at(WORLD, 31, 31, NOW.toEpochMilli()).orElseThrow().claim());
    }

    @Test
    void largerThan1024IsRefusedAndLeavesTheVoucherUnused() throws Exception {
        ClaimService service = service(NOW);

        assertRejected(ClaimService.Rejection.STARTER_TOO_LARGE, service.useStarter(ALICE, ClaimArea.between(WORLD, 0, 0, 31, 32)));
        assertFalse(await(service.starterUsed(ALICE)));
    }

    @Test
    void theVoucherWorksOnceEvenAfterTheClaimExpires() throws Exception {
        created(service(NOW).useStarter(ALICE, ClaimArea.between(WORLD, 0, 0, 9, 9)));

        assertRejected(ClaimService.Rejection.STARTER_USED, service(NOW).useStarter(ALICE, ClaimArea.between(WORLD, 50, 50, 59, 59)));
        assertRejected(ClaimService.Rejection.STARTER_USED,
                service(NOW.plus(Duration.ofDays(8))).useStarter(ALICE, ClaimArea.between(WORLD, 50, 50, 59, 59)));
    }

    @Test
    void aRefusedStarterClaimKeepsTheVoucher() throws Exception {
        created(service(NOW).create(BOB, ClaimArea.between(WORLD, 0, 0, 9, 9), Duration.ofDays(3)));

        assertRejected(ClaimService.Rejection.OVERLAP, service(NOW).useStarter(ALICE, ClaimArea.between(WORLD, 5, 5, 20, 20)));
        assertFalse(await(service(NOW).starterUsed(ALICE)));
        created(service(NOW).useStarter(ALICE, ClaimArea.between(WORLD, 50, 50, 59, 59)));
    }

    @Test
    void theStarterClaimCountsTowardsTheLimits() throws Exception {
        for (int i = 0; i < 3; i++) {
            created(service(NOW).create(ALICE, ClaimArea.between(WORLD, i * 100, 0, i * 100 + 9, 9), Duration.ofDays(3)));
        }

        assertRejected(ClaimService.Rejection.TOO_MANY_CLAIMS, service(NOW).useStarter(ALICE, ClaimArea.between(WORLD, 500, 0, 509, 9)));
        assertFalse(await(service(NOW).starterUsed(ALICE)));
    }

    @Test
    void racingUsesOfOneVoucherLetOnlyOneThrough() throws Exception {
        List<CompletableFuture<ClaimService.CreateResult>> attempts = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            attempts.add(service(NOW).useStarter(ALICE, ClaimArea.between(WORLD, i * 100, 0, i * 100 + 9, 9)));
        }
        long created = 0;
        for (CompletableFuture<ClaimService.CreateResult> attempt : attempts) {
            if (await(attempt) instanceof ClaimService.CreateResult.Created) {
                created++;
            }
        }

        assertEquals(1, created);
        assertEquals(1, count("SELECT count(*) FROM starter_vouchers"));
        assertEquals(1, count("SELECT count(*) FROM claims"));
    }

    private ClaimService service(Instant now) {
        return new ClaimService(database, Clock.fixed(now, ZoneOffset.UTC));
    }

    private long count(String sql) throws Exception {
        return await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql); ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getLong(1);
            }
        }));
    }

    private void exec(String sql) throws Exception {
        await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.execute();
            }
            return null;
        }));
    }

    private static Claim created(CompletableFuture<ClaimService.CreateResult> future) throws Exception {
        return assertInstanceOf(ClaimService.CreateResult.Created.class, await(future)).claim();
    }

    private static void assertRejected(ClaimService.Rejection reason, CompletableFuture<ClaimService.CreateResult> future)
            throws Exception {
        assertEquals(reason, assertInstanceOf(ClaimService.CreateResult.Rejected.class, await(future)).reason());
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }
}
