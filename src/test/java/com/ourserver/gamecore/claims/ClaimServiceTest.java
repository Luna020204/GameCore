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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GC-101: creating and finding claims on a real migrated SQLite file. */
class ClaimServiceTest {

    private static final Logger LOGGER = Logger.getLogger(ClaimServiceTest.class.getName());
    private static final Instant NOW = Instant.parse("2026-11-21T12:00:00Z");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-4222-8222-222222222222");

    @TempDir
    Path tempDir;

    private DatabaseManager database;

    @BeforeEach
    void open() throws Exception {
        database = openDatabase();
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(database));
        for (UUID player : List.of(ALICE, BOB)) {
            await(database.submit(connection -> {
                try (PreparedStatement statement = connection.prepareStatement("INSERT INTO players VALUES (?, ?, 1, 1)")) {
                    statement.setString(1, player.toString());
                    statement.setString(2, "p" + player.toString().substring(0, 4));
                    statement.execute();
                }
                return null;
            }));
        }
    }

    @AfterEach
    void close() {
        database.close();
    }

    @Test
    void aCreatedClaimIsFoundOverEveryColumnItCovers() throws Exception {
        Claim claim = created(service(NOW).create(ALICE, ClaimArea.between(WORLD, -5, -5, 5, 5), Duration.ofDays(7)));

        assertEquals(ALICE, claim.owner());
        assertEquals(NOW.toEpochMilli(), claim.createdAt());
        assertEquals(NOW.plus(Duration.ofDays(7)).toEpochMilli(), claim.expiresAt());
        assertEquals(claim, await(service(NOW).claimAt(WORLD, -5, 5)).orElseThrow());
        assertEquals(claim, await(service(NOW).claimAt(WORLD, 0, 0)).orElseThrow());
        assertTrue(await(service(NOW).claimAt(WORLD, 6, 0)).isEmpty());
    }

    @Test
    void overlappingAnActiveClaimIsRefusedEvenByTheSameOwner() throws Exception {
        created(service(NOW).create(ALICE, ClaimArea.between(WORLD, 0, 0, 9, 9), Duration.ofDays(3)));

        assertRejected(ClaimService.Rejection.OVERLAP,
                service(NOW).create(BOB, ClaimArea.between(WORLD, 9, 9, 20, 20), Duration.ofDays(3)));
        assertRejected(ClaimService.Rejection.OVERLAP,
                service(NOW).create(ALICE, ClaimArea.between(WORLD, 2, 2, 3, 3), Duration.ofDays(3)));
        created(service(NOW).create(BOB, ClaimArea.between(WORLD, 10, 0, 20, 9), Duration.ofDays(3)));
        assertEquals(2, count());
    }

    @Test
    void anExpiredClaimNoLongerProtectsOrBlocks() throws Exception {
        created(service(NOW).create(ALICE, ClaimArea.between(WORLD, 0, 0, 9, 9), Duration.ofDays(3)));
        Instant expiry = NOW.plus(Duration.ofDays(3));

        assertTrue(await(service(expiry.minusMillis(1)).claimAt(WORLD, 1, 1)).isPresent());
        assertTrue(await(service(expiry).claimAt(WORLD, 1, 1)).isEmpty(), "protection ends at the moment of expiry");
        // GC-106: the ground is locked for 30 minutes after the expiry, then free for anyone.
        assertRejected(ClaimService.Rejection.LOCKED_OUT,
                service(expiry).create(BOB, ClaimArea.between(WORLD, 0, 0, 9, 9), Duration.ofDays(3)));
        created(service(expiry.plus(ClaimService.LOCKOUT)).create(BOB, ClaimArea.between(WORLD, 0, 0, 9, 9), Duration.ofDays(3)));
    }

    @Test
    void refusalsWriteNothing() throws Exception {
        assertRejected(ClaimService.Rejection.UNKNOWN_PLAYER,
                service(NOW).create(UUID.randomUUID(), ClaimArea.between(WORLD, 0, 0, 1, 1), Duration.ofDays(3)));
        assertRejected(ClaimService.Rejection.INVALID_DURATION,
                service(NOW).create(ALICE, ClaimArea.between(WORLD, 0, 0, 1, 1), Duration.ofDays(31)));
        assertRejected(ClaimService.Rejection.INVALID_DURATION,
                service(NOW).create(ALICE, ClaimArea.between(WORLD, 0, 0, 1, 1), Duration.ZERO));
        assertEquals(0, count());
    }

    @Test
    void claimsSurviveARestartAndListNewestFirst() throws Exception {
        Claim first = created(service(NOW).create(ALICE, ClaimArea.between(WORLD, 0, 0, 1, 1), Duration.ofDays(3)));
        Claim second = created(service(NOW.plusSeconds(60)).create(ALICE, ClaimArea.between(WORLD, 50, 50, 51, 51),
                Duration.ofDays(30)));

        database.close();
        database = openDatabase();

        assertEquals(List.of(second, first), await(service(NOW).claimsOf(ALICE)));
        assertEquals(List.of(), await(service(NOW).claimsOf(BOB)));
    }

    @Test
    void concurrentClaimsOverTheSameGroundLetOnlyOneThrough() throws Exception {
        List<CompletableFuture<ClaimService.CreateResult>> attempts = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            attempts.add(service(NOW).create(i % 2 == 0 ? ALICE : BOB, ClaimArea.between(WORLD, i, i, 20 + i, 20 + i),
                    Duration.ofDays(3)));
        }
        long created = 0;
        for (CompletableFuture<ClaimService.CreateResult> attempt : attempts) {
            if (await(attempt) instanceof ClaimService.CreateResult.Created) {
                created++;
            }
        }

        assertEquals(1, created);
        assertEquals(1, count());
    }

    // --- GC-103 members and the index ---

    @Test
    void aCreatedClaimIsInTheIndexAtOnce() throws Exception {
        ClaimService service = service(NOW);
        Claim claim = created(service.create(ALICE, ClaimArea.between(WORLD, 0, 0, 9, 9), Duration.ofDays(3)));

        assertEquals(claim, service.index().at(WORLD, 5, 5, NOW.toEpochMilli()).orElseThrow().claim());
    }

    @Test
    void onlyTheOwnerChangesRolesAndTheIndexFollows() throws Exception {
        ClaimService service = service(NOW);
        Claim claim = created(service.create(ALICE, ClaimArea.between(WORLD, 0, 0, 9, 9), Duration.ofDays(3)));
        UUID id = claim.claimId();

        assertEquals(ClaimService.MemberChange.NOT_OWNER, await(service.setMember(BOB, id, BOB, ClaimRole.MANAGER)));
        assertEquals(ClaimService.MemberChange.OWNER_ITSELF, await(service.setMember(ALICE, id, ALICE, ClaimRole.MEMBER)));
        assertEquals(ClaimService.MemberChange.UNKNOWN_PLAYER,
                await(service.setMember(ALICE, id, UUID.randomUUID(), ClaimRole.MEMBER)));
        assertEquals(ClaimService.MemberChange.NO_CLAIM, await(service.setMember(ALICE, UUID.randomUUID(), BOB, ClaimRole.MEMBER)));
        assertEquals(ClaimRole.VISITOR, service.index().byId(id).orElseThrow().roleOf(BOB));

        assertEquals(ClaimService.MemberChange.CHANGED, await(service.setMember(ALICE, id, BOB, ClaimRole.MEMBER)));
        assertEquals(ClaimRole.MEMBER, service.index().byId(id).orElseThrow().roleOf(BOB));
        assertEquals(ClaimService.MemberChange.CHANGED, await(service.setMember(ALICE, id, BOB, ClaimRole.MANAGER)));
        assertEquals(ClaimRole.MANAGER, service.index().byId(id).orElseThrow().roleOf(BOB));

        assertEquals(ClaimService.MemberChange.CHANGED, await(service.removeMember(ALICE, id, BOB)));
        assertEquals(ClaimRole.VISITOR, service.index().byId(id).orElseThrow().roleOf(BOB));
        assertEquals(ClaimService.MemberChange.NOT_A_MEMBER, await(service.removeMember(ALICE, id, BOB)));
    }

    @Test
    void theIndexIsRebuiltWithMembersAfterARestart() throws Exception {
        ClaimService service = service(NOW);
        Claim claim = created(service.create(ALICE, ClaimArea.between(WORLD, 0, 0, 9, 9), Duration.ofDays(3)));
        created(service.create(BOB, ClaimArea.between(WORLD, 100, 100, 101, 101), Duration.ofDays(3)));
        await(service.setMember(ALICE, claim.claimId(), BOB, ClaimRole.MEMBER));

        database.close();
        database = openDatabase();
        ClaimService restarted = service(NOW.plusSeconds(10));
        await(restarted.loadIndex());

        assertEquals(2, restarted.index().size());
        ActiveClaim loaded = restarted.index().at(WORLD, 1, 1, NOW.plusSeconds(10).toEpochMilli()).orElseThrow();
        assertEquals(claim, loaded.claim());
        assertEquals(ClaimRole.MEMBER, loaded.roleOf(BOB));
    }

    @Test
    void expiredClaimsAreNotLoadedIntoTheIndex() throws Exception {
        created(service(NOW).create(ALICE, ClaimArea.between(WORLD, 0, 0, 9, 9), Duration.ofDays(3)));

        ClaimService later = service(NOW.plus(Duration.ofDays(3)));
        await(later.loadIndex());

        assertEquals(0, later.index().size());
    }

    // --- GC-102 limits ---

    @Test
    void aFourthActiveClaimIsRefused() throws Exception {
        for (int i = 0; i < 3; i++) {
            created(service(NOW).create(ALICE, ClaimArea.between(WORLD, i * 100, 0, i * 100 + 9, 9), Duration.ofDays(3)));
        }

        assertRejected(ClaimService.Rejection.TOO_MANY_CLAIMS,
                service(NOW).create(ALICE, ClaimArea.between(WORLD, 500, 0, 509, 9), Duration.ofDays(3)));
        created(service(NOW).create(BOB, ClaimArea.between(WORLD, 500, 0, 509, 9), Duration.ofDays(3)));
    }

    @Test
    void totalAreaMayReachButNotPass32768() throws Exception {
        // 128 x 128 = 16,384, twice = 32,768 exactly.
        created(service(NOW).create(ALICE, ClaimArea.between(WORLD, 0, 0, 127, 127), Duration.ofDays(3)));
        created(service(NOW).create(ALICE, ClaimArea.between(WORLD, 200, 0, 327, 127), Duration.ofDays(3)));

        assertRejected(ClaimService.Rejection.TOO_MUCH_AREA,
                service(NOW).create(ALICE, ClaimArea.between(WORLD, 400, 0, 400, 0), Duration.ofDays(3)));
    }

    @Test
    void aSingleClaimLargerThanTheTotalIsRefused() throws Exception {
        assertRejected(ClaimService.Rejection.TOO_MUCH_AREA,
                service(NOW).create(ALICE, ClaimArea.between(WORLD, 0, 0, 255, 128), Duration.ofDays(3)));
        created(service(NOW).create(ALICE, ClaimArea.between(WORLD, 0, 0, 255, 127), Duration.ofDays(3)));
    }

    @Test
    void expiredClaimsNoLongerCountTowardsTheLimits() throws Exception {
        for (int i = 0; i < 3; i++) {
            created(service(NOW).create(ALICE, ClaimArea.between(WORLD, i * 100, 0, i * 100 + 9, 9), Duration.ofDays(3)));
        }
        Instant later = NOW.plus(Duration.ofDays(3));

        created(service(later).create(ALICE, ClaimArea.between(WORLD, 500, 0, 509, 9), Duration.ofDays(3)));
    }

    @Test
    void concurrentClaimsOfOneOwnerStopAtThree() throws Exception {
        List<CompletableFuture<ClaimService.CreateResult>> attempts = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            attempts.add(service(NOW).create(ALICE, ClaimArea.between(WORLD, i * 100, 0, i * 100 + 9, 9), Duration.ofDays(3)));
        }
        long created = 0;
        for (CompletableFuture<ClaimService.CreateResult> attempt : attempts) {
            if (await(attempt) instanceof ClaimService.CreateResult.Created) {
                created++;
            }
        }

        assertEquals(3, created);
        assertEquals(3, count());
    }

    private ClaimService service(Instant now) {
        return new ClaimService(database, Clock.fixed(now, ZoneOffset.UTC));
    }

    private DatabaseManager openDatabase() throws Exception {
        DatabaseManager manager = new DatabaseManager(tempDir.resolve("gamecore.db"), LOGGER);
        await(manager.open());
        return manager;
    }

    private long count() throws Exception {
        return await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("SELECT count(*) FROM claims");
                 ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getLong(1);
            }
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
