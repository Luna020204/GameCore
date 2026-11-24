package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import com.ourserver.gamecore.economy.EconomyServices;
import com.ourserver.gamecore.economy.EconomySettings;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.Reason;
import com.ourserver.gamecore.economy.TransactionId;
import com.ourserver.gamecore.economy.WalletResult;
import com.ourserver.gamecore.economy.WalletService;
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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** GC-104: claim prices, and buying and renewing with the fee in the same transaction. */
class ClaimPurchaseTest {

    private static final Logger LOGGER = Logger.getLogger(ClaimPurchaseTest.class.getName());
    private static final Instant NOW = Instant.parse("2026-11-21T12:00:00Z");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final ClaimArea STARTER_SIZE = ClaimArea.between(WORLD, 0, 0, 31, 31); // 1,024 blocks

    @TempDir
    Path tempDir;

    private DatabaseManager database;
    private WalletService wallets;

    @BeforeEach
    void open() throws Exception {
        database = new DatabaseManager(tempDir.resolve("gamecore.db"), LOGGER);
        await(database.open());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(database));
        wallets = EconomyServices.create(database, EconomySettings.parse(0L), Clock.fixed(NOW, ZoneOffset.UTC), LOGGER).wallets();
        for (UUID player : List.of(ALICE, BOB)) {
            exec("INSERT INTO players VALUES ('" + player + "', 'p" + player.toString().substring(0, 4) + "', 1, 1)");
            exec("INSERT INTO wallets VALUES ('" + player + "', 0, 1, 1)");
        }
        give(ALICE, Money.parse("10000.00"));
    }

    @AfterEach
    void close() {
        database.close();
    }

    @Test
    void pricesMatchTheGddExamples() {
        assertEquals(Money.parse("615.00"), ClaimPricing.price(1_024, 3));
        assertEquals(Money.parse("1291.00"), ClaimPricing.price(1_024, 7));
        assertEquals(Money.parse("4608.00"), ClaimPricing.price(1_024, 30));
        assertEquals(Money.parse("147456.00"), ClaimPricing.price(32_768, 30));
        assertEquals(Money.parse("1.00"), ClaimPricing.price(1, 3), "$0.60 rounds up to $1.00");
        assertThrows(IllegalArgumentException.class, () -> ClaimPricing.price(1_024, 5));
        assertThrows(IllegalArgumentException.class, () -> ClaimPricing.price(0, 3));
    }

    @Test
    void buyingChargesTheFeeAndCreatesTheClaimTogether() throws Exception {
        ClaimService service = service(NOW);

        ClaimService.PurchaseResult.Paid paid = assertInstanceOf(ClaimService.PurchaseResult.Paid.class,
                await(service.buy(ALICE, STARTER_SIZE, 7)));

        assertEquals(Money.parse("1291.00"), paid.price());
        assertEquals(NOW.plus(Duration.ofDays(7)).toEpochMilli(), paid.claim().expiresAt());
        assertEquals(Money.parse("8709.00"), balance(ALICE));
        assertEquals(paid.claim(), service.index().at(WORLD, 5, 5, NOW.toEpochMilli()).orElseThrow().claim());
        assertEquals(List.of("SINK|claim.purchase|129100"),
                strings("SELECT type || '|' || reason || '|' || amount_minor FROM ledger_entries WHERE from_uuid = '" + ALICE + "'"));
    }

    @Test
    void notEnoughMoneyCreatesNothingAndChargesNothing() throws Exception {
        ClaimService service = service(NOW);

        ClaimService.PurchaseResult.NotPaid notPaid = assertInstanceOf(ClaimService.PurchaseResult.NotPaid.class,
                await(service.buy(BOB, STARTER_SIZE, 30)));

        assertEquals(Money.parse("4608.00"), notPaid.price());
        assertEquals(Money.ZERO, balance(BOB));
        assertEquals(List.of("0"), strings("SELECT count(*) FROM claims"));
        assertEquals(0, service.index().size());
    }

    @Test
    void aClaimRuleRefusalChargesNothing() throws Exception {
        ClaimService service = service(NOW);
        assertInstanceOf(ClaimService.PurchaseResult.Paid.class, await(service.buy(ALICE, STARTER_SIZE, 3)));
        Money before = balance(ALICE);

        ClaimService.PurchaseResult.Rejected rejected = assertInstanceOf(ClaimService.PurchaseResult.Rejected.class,
                await(service.buy(ALICE, ClaimArea.between(WORLD, 31, 31, 40, 40), 3)));

        assertEquals(ClaimService.Rejection.OVERLAP, rejected.reason());
        assertEquals(before, balance(ALICE));
        assertEquals(ClaimService.Rejection.INVALID_DURATION, assertInstanceOf(ClaimService.PurchaseResult.Rejected.class,
                await(service.buy(ALICE, ClaimArea.between(WORLD, 100, 100, 101, 101), 5))).reason());
    }

    @Test
    void renewingExtendsFromTheCurrentExpiryAndCharges() throws Exception {
        ClaimService service = service(NOW);
        Claim claim = assertInstanceOf(ClaimService.PurchaseResult.Paid.class, await(service.buy(ALICE, STARTER_SIZE, 3))).claim();

        ClaimService later = service(NOW.plus(Duration.ofDays(1)));
        await(later.loadIndex());
        ClaimService.PurchaseResult.Paid renewed = assertInstanceOf(ClaimService.PurchaseResult.Paid.class,
                await(later.renew(ALICE, claim.claimId(), 7)));

        assertEquals(claim.expiresAt() + Duration.ofDays(7).toMillis(), renewed.claim().expiresAt());
        assertEquals(Money.parse("8094.00"), balance(ALICE), "10,000 - 615 - 1,291");
        assertEquals(renewed.claim().expiresAt(),
                later.index().byId(claim.claimId()).orElseThrow().claim().expiresAt());
        assertEquals(List.of(Long.toString(renewed.claim().expiresAt())),
                strings("SELECT expires_at FROM claims WHERE claim_id = '" + claim.claimId() + "'"));
    }

    @Test
    void onlyTheOwnerRenewsAndOnlyWhileActive() throws Exception {
        ClaimService service = service(NOW);
        Claim claim = assertInstanceOf(ClaimService.PurchaseResult.Paid.class, await(service.buy(ALICE, STARTER_SIZE, 3))).claim();
        give(BOB, Money.parse("1000.00"));

        assertEquals(ClaimService.Rejection.NOT_OWNER, assertInstanceOf(ClaimService.PurchaseResult.Rejected.class,
                await(service.renew(BOB, claim.claimId(), 3))).reason());

        ClaimService expired = service(NOW.plus(Duration.ofDays(3)));
        await(expired.loadIndex());
        assertEquals(ClaimService.Rejection.NOT_ACTIVE, assertInstanceOf(ClaimService.PurchaseResult.Rejected.class,
                await(expired.renew(ALICE, claim.claimId(), 3))).reason());
        assertEquals(Money.parse("1000.00"), balance(BOB));
    }

    @Test
    void aServiceWithoutPaymentsRefusesToSell() {
        ClaimService free = new ClaimService(database, Clock.fixed(NOW, ZoneOffset.UTC));

        assertThrows(IllegalStateException.class, () -> free.buy(ALICE, STARTER_SIZE, 3));
    }

    private ClaimService service(Instant now) {
        return new ClaimService(database, Clock.fixed(now, ZoneOffset.UTC), wallets);
    }

    private void give(UUID player, Money amount) throws Exception {
        assertInstanceOf(WalletResult.Applied.class,
                await(wallets.mint(TransactionId.random(), player, amount, Reason.of("test.grant"))));
    }

    private Money balance(UUID player) throws Exception {
        return await(wallets.wallet(player)).orElseThrow().balance();
    }

    private void exec(String sql) throws Exception {
        await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.execute();
            }
            return null;
        }));
    }

    private List<String> strings(String sql) throws Exception {
        return await(database.submit(connection -> {
            List<String> values = new java.util.ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql); ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    values.add(result.getString(1));
                }
            }
            return values;
        }));
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }
}
