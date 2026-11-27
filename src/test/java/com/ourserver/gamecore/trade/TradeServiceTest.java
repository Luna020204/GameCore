package com.ourserver.gamecore.trade;

import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import com.ourserver.gamecore.economy.EconomyServices;
import com.ourserver.gamecore.economy.EconomySettings;
import com.ourserver.gamecore.economy.MarketSettings;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.WalletService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The player market on a real migrated SQLite file, through the real wallet service. */
class TradeServiceTest {

    private static final Logger LOGGER = Logger.getLogger(TradeServiceTest.class.getName());
    private static final UUID SELLER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID BUYER = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID OTHER = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final byte[] ITEM = {1, 2, 3, 4};

    @TempDir
    Path tempDir;

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-27T12:00:00Z"));
    private final Clock clock = new Clock() {
        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    };

    private DatabaseManager database;
    private WalletService wallets;
    private TradeService trade;

    @BeforeEach
    void open() throws Exception {
        database = new DatabaseManager(tempDir.resolve("gamecore.db"), LOGGER);
        await(database.open());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(database));
        exec("INSERT INTO players VALUES ('" + SELLER + "', 'seller', 1, 1)");
        exec("INSERT INTO players VALUES ('" + BUYER + "', 'buyer', 1, 1)");
        exec("INSERT INTO players VALUES ('" + OTHER + "', 'other', 1, 1)");
        exec("INSERT INTO wallets VALUES ('" + SELLER + "', 0, 1, 1)");
        exec("INSERT INTO wallets VALUES ('" + BUYER + "', 0, 1, 1)");
        exec("INSERT INTO wallets VALUES ('" + OTHER + "', 0, 1, 1)");
        EconomyServices economy = EconomyServices.create(database, EconomySettings.parse(0L), MarketSettings.NONE, clock, LOGGER);
        wallets = economy.wallets();
        await(wallets.mint(com.ourserver.gamecore.economy.TransactionId.of("grant:buyer"), BUYER, Money.ofMinor(100_000),
                com.ourserver.gamecore.economy.Reason.of("admin.grant")));
        trade = new TradeService(database, wallets, new TradeSettings(3, Duration.ofHours(48), 5), clock);
    }

    @AfterEach
    void close() throws Exception {
        database.close();
    }

    @Test
    void aPurchasePaysTheSellerLessTheFeeAndTheItemWaitsForTheBuyer() throws Exception {
        long id = listed(trade.list(SELLER, ITEM, "diamond sword", 1, Money.ofMinor(10_000)));
        TradeService.Page page = await(trade.page(0, 45));
        assertEquals(1, page.total());
        assertArrayEquals(ITEM, page.listings().getFirst().item());

        TradeService.BuyResult.Bought bought = assertInstanceOf(TradeService.BuyResult.Bought.class, await(trade.buy(BUYER, id)));
        assertEquals(Money.ofMinor(9_500), bought.sellerGot());
        assertEquals(Money.ofMinor(9_500), balance(SELLER));
        assertEquals(Money.ofMinor(90_000), balance(BUYER));
        assertEquals(0, await(trade.page(0, 45)).total(), "sold listings leave the market");

        List<TradeService.Listing> collected = await(trade.collect(BUYER));
        assertEquals(1, collected.size());
        assertArrayEquals(ITEM, collected.getFirst().item());
        assertTrue(await(trade.collect(BUYER)).isEmpty(), "each item is handed out once");
    }

    @Test
    void aListingCanBeBoughtOnlyOnce() throws Exception {
        long id = listed(trade.list(SELLER, ITEM, "item", 1, Money.ofMinor(1_000)));
        await(wallets.mint(com.ourserver.gamecore.economy.TransactionId.of("grant:other"), OTHER, Money.ofMinor(5_000),
                com.ourserver.gamecore.economy.Reason.of("admin.grant")));
        assertInstanceOf(TradeService.BuyResult.Bought.class, await(trade.buy(BUYER, id)));
        assertInstanceOf(TradeService.BuyResult.Gone.class, await(trade.buy(OTHER, id)));
        assertEquals(Money.ofMinor(5_000), balance(OTHER), "the second buyer pays nothing");
    }

    @Test
    void sellersCannotBuyTheirOwnAndBuyersNeedTheMoney() throws Exception {
        long cheap = listed(trade.list(SELLER, ITEM, "item", 1, Money.ofMinor(1_000)));
        assertInstanceOf(TradeService.BuyResult.OwnListing.class, await(trade.buy(SELLER, cheap)));
        long dear = listed(trade.list(SELLER, ITEM, "item", 1, Money.ofMinor(200_000)));
        assertInstanceOf(TradeService.BuyResult.NotEnoughMoney.class, await(trade.buy(BUYER, dear)));
        assertEquals(Money.ofMinor(100_000), balance(BUYER));
        assertEquals(2, await(trade.page(0, 45)).total(), "a refused purchase leaves the listing up");
    }

    @Test
    void cancelledAndExpiredListingsComeBackToTheSeller() throws Exception {
        long first = listed(trade.list(SELLER, ITEM, "first", 1, Money.ofMinor(1_000)));
        listed(trade.list(SELLER, ITEM, "second", 1, Money.ofMinor(1_000)));
        assertTrue(await(trade.cancel(SELLER, first)));
        assertEquals(false, await(trade.cancel(OTHER, first)), "only the seller cancels, once");
        assertEquals(1, await(trade.waiting(SELLER)));

        now.set(now.get().plus(Duration.ofHours(49)));
        assertEquals(List.of(SELLER), await(trade.expire()));
        assertEquals(0, await(trade.page(0, 45)).total());
        assertEquals(2, await(trade.collect(SELLER)).size());
        assertInstanceOf(TradeService.BuyResult.Gone.class, await(trade.buy(BUYER, first)));
    }

    @Test
    void aSellerHasAtMostTheConfiguredListings() throws Exception {
        for (int i = 0; i < 3; i++) {
            listed(trade.list(SELLER, ITEM, "item", 1, Money.ofMinor(100)));
        }
        assertInstanceOf(TradeService.ListResult.TooMany.class, await(trade.list(SELLER, ITEM, "item", 1, Money.ofMinor(100))));
    }

    @Test
    void theFeeIsRoundedDown() {
        assertEquals(Money.ofMinor(0), TradeService.fee(Money.ofMinor(19), 5));
        assertEquals(Money.ofMinor(1), TradeService.fee(Money.ofMinor(20), 5));
        assertEquals(Money.ofMinor(500), TradeService.fee(Money.ofMinor(10_000), 5));
    }

    private long listed(CompletableFuture<TradeService.ListResult> future) throws Exception {
        return assertInstanceOf(TradeService.ListResult.Listed.class, await(future)).id();
    }

    private Money balance(UUID owner) throws Exception {
        return await(wallets.wallet(owner)).orElseThrow().balance();
    }

    private void exec(String sql) throws Exception {
        await(database.submit(connection -> {
            try (java.sql.PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.executeUpdate();
            }
            return null;
        }));
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }
}
