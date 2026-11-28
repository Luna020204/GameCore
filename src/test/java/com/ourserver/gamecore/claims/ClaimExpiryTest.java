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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GC-106: the moment of expiry, the 30-minute lockout and the 24-hour warning (GDD 2.5). */
class ClaimExpiryTest {

    private static final Logger LOGGER = Logger.getLogger(ClaimExpiryTest.class.getName());
    private static final Instant NOW = Instant.parse("2026-11-21T12:00:00Z");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final ClaimArea GROUND = ClaimArea.between(WORLD, 0, 0, 9, 9);

    @TempDir
    Path tempDir;

    private DatabaseManager database;
    private Instant expiry;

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
        assertInstanceOf(ClaimService.CreateResult.Created.class,
                await(service(NOW).create(ALICE, GROUND, Duration.ofDays(3))));
        expiry = NOW.plus(Duration.ofDays(3));
    }

    @AfterEach
    void close() {
        database.close();
    }

    @Test
    void protectionLastsUntilOneMillisecondBeforeExpiry() throws Exception {
        assertTrue(await(service(expiry.minusMillis(1)).claimAt(WORLD, 5, 5)).isPresent());
        assertTrue(await(service(expiry).claimAt(WORLD, 5, 5)).isEmpty());
    }

    @Test
    void nobodyMayClaimTheGroundForThirtyMinutesNotEvenTheOldOwner() throws Exception {
        for (Instant at : List.of(expiry, expiry.plusSeconds(60), expiry.plus(ClaimService.LOCKOUT).minusMillis(1))) {
            assertRejected(ClaimService.Rejection.LOCKED_OUT, service(at).create(BOB, GROUND, Duration.ofDays(3)));
            assertRejected(ClaimService.Rejection.LOCKED_OUT, service(at).create(ALICE, GROUND, Duration.ofDays(3)));
        }
    }

    @Test
    void touchingTheOldGroundAtAllIsLockedButNextToItIsNot() throws Exception {
        assertRejected(ClaimService.Rejection.LOCKED_OUT,
                service(expiry).create(BOB, ClaimArea.between(WORLD, 9, 9, 30, 30), Duration.ofDays(3)));
        assertInstanceOf(ClaimService.CreateResult.Created.class,
                await(service(expiry).create(BOB, ClaimArea.between(WORLD, 10, 0, 30, 9), Duration.ofDays(3))));
    }

    @Test
    void theStarterVoucherIsLockedOutTooAndStaysUnused() throws Exception {
        assertRejected(ClaimService.Rejection.LOCKED_OUT, service(expiry).useStarter(BOB, GROUND));
        assertFalse(await(service(expiry).starterUsed(BOB)));
    }

    @Test
    void afterThirtyMinutesAnyoneMayClaimIt() throws Exception {
        assertInstanceOf(ClaimService.CreateResult.Created.class,
                await(service(expiry.plus(ClaimService.LOCKOUT)).create(BOB, GROUND, Duration.ofDays(3))));
    }

    @Test
    void theLockoutSurvivesARestart() throws Exception {
        database.close();
        database = openDatabase();

        assertRejected(ClaimService.Rejection.LOCKED_OUT, service(expiry.plusSeconds(120)).create(BOB, GROUND, Duration.ofDays(3)));
    }

    @Test
    void warningsStart24HoursBeforeExpiryAndStopAtIt() {
        Claim claim = new Claim(UUID.randomUUID(), ALICE, GROUND, NOW.toEpochMilli(), expiry.toEpochMilli());
        Instant warnFrom = expiry.minus(ClaimService.EXPIRY_WARNING);

        assertFalse(ClaimService.needsExpiryWarning(claim, warnFrom.minusMillis(1).toEpochMilli()));
        assertTrue(ClaimService.needsExpiryWarning(claim, warnFrom.toEpochMilli()));
        assertTrue(ClaimService.needsExpiryWarning(claim, expiry.minusMillis(1).toEpochMilli()));
        assertFalse(ClaimService.needsExpiryWarning(claim, expiry.toEpochMilli()), "already expired");
    }

    @Test
    void timesReadNaturally() {
        assertEquals("23 hours", ClaimExpiryNotifier.timeLeft(Duration.ofHours(23).plusMinutes(59).toMillis()));
        assertEquals("1 hour", ClaimExpiryNotifier.timeLeft(Duration.ofMinutes(61).toMillis()));
        assertEquals("45 minutes", ClaimExpiryNotifier.timeLeft(Duration.ofMinutes(45).toMillis()));
        assertEquals("less than a minute", ClaimExpiryNotifier.timeLeft(59_000));
        assertEquals(30, ClaimService.lockoutMinutesLeft(Duration.ofMinutes(30).toMillis(), 0));
        assertEquals(1, ClaimService.lockoutMinutesLeft(1, 0), "rounded up");
        assertEquals(5L * 60 * 20, ClaimExpiryNotifier.CHECK_TICKS);
    }

    @Test
    void theIndexListsAnOwnersClaims() throws Exception {
        ClaimService service = service(NOW);
        await(service.loadIndex());

        assertEquals(1, service.index().ofOwner(ALICE).size());
        assertEquals(0, service.index().ofOwner(BOB).size());
    }

    @Test
    void adminCanBringTheExpiryForwardAndTheClaimThenExpiresOnItsOwn() throws Exception {
        ClaimService admin = service(NOW);
        await(admin.loadIndex());
        UUID claimId = await(admin.claimAt(WORLD, 5, 5)).orElseThrow().claimId();
        Instant soon = NOW.plusSeconds(60);
        Claim moved = await(admin.adminSetExpiry(claimId, soon.toEpochMilli())).orElseThrow();
        assertEquals(soon.toEpochMilli(), moved.expiresAt());
        assertTrue(admin.index().at(WORLD, 5, 5, soon.minusMillis(1).toEpochMilli()).isPresent());
        assertTrue(admin.index().at(WORLD, 5, 5, soon.toEpochMilli()).isEmpty());
        assertTrue(await(service(soon.minusMillis(1)).claimAt(WORLD, 5, 5)).isPresent());
        assertTrue(await(service(soon).claimAt(WORLD, 5, 5)).isEmpty());
        // The lockout follows the new expiry, as with a real one.
        assertRejected(ClaimService.Rejection.LOCKED_OUT, service(soon).create(BOB, GROUND, Duration.ofDays(3)));
    }

    @Test
    void adminExpiryMustBeInTheFutureAndOnlyForActiveClaims() throws Exception {
        ClaimService admin = service(NOW);
        await(admin.loadIndex());
        UUID claimId = await(admin.claimAt(WORLD, 5, 5)).orElseThrow().claimId();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> admin.adminSetExpiry(claimId, NOW.toEpochMilli()));
        assertTrue(await(admin.adminSetExpiry(UUID.randomUUID(), NOW.plusSeconds(60).toEpochMilli())).isEmpty());
    }

    @Test
    void theOwnerCanAbandonAClaimWhichThenEndsAtOnceWithTheUsualLockout() throws Exception {
        Instant later = NOW.plusSeconds(3600);
        ClaimService owner = service(later);
        await(owner.loadIndex());
        UUID claimId = await(owner.claimAt(WORLD, 5, 5)).orElseThrow().claimId();

        assertEquals(ClaimService.AbandonResult.NOT_OWNER, await(owner.abandon(BOB, claimId)));
        assertTrue(owner.index().at(WORLD, 5, 5, later.toEpochMilli()).isPresent(), "someone else cannot abandon it");

        assertEquals(ClaimService.AbandonResult.ABANDONED, await(owner.abandon(ALICE, claimId)));
        assertTrue(owner.index().at(WORLD, 5, 5, later.toEpochMilli()).isEmpty(), "protection ends at once");
        assertTrue(await(service(later).claimAt(WORLD, 5, 5)).isEmpty(), "and is stored");
        assertEquals(ClaimService.AbandonResult.NOT_ACTIVE, await(owner.abandon(ALICE, claimId)));
        assertRejected(ClaimService.Rejection.LOCKED_OUT, service(later.plusSeconds(60)).create(ALICE, GROUND, Duration.ofDays(3)));
        assertInstanceOf(ClaimService.CreateResult.Created.class,
                await(service(later.plus(ClaimService.LOCKOUT)).create(BOB, GROUND, Duration.ofDays(3))));
    }

    @Test
    void theAbandonPromptSaysWhatItCostsAndHasTwoButtons() {
        String text = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(ClaimCommand.abandonPrompt(GROUND));
        assertTrue(text.startsWith("Abandon this claim? 10 × 10 = 100 blocks"), text);
        assertTrue(text.contains("Nothing is refunded"), text);
        assertTrue(text.contains("[Abandon it] [Keep it]"), text);
    }

    private ClaimService service(Instant now) {
        return new ClaimService(database, Clock.fixed(now, ZoneOffset.UTC));
    }

    private DatabaseManager openDatabase() throws Exception {
        DatabaseManager manager = new DatabaseManager(tempDir.resolve("gamecore.db"), LOGGER);
        await(manager.open());
        return manager;
    }

    private static void assertRejected(ClaimService.Rejection reason, CompletableFuture<ClaimService.CreateResult> future)
            throws Exception {
        assertEquals(reason, assertInstanceOf(ClaimService.CreateResult.Rejected.class, await(future)).reason());
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }
}
