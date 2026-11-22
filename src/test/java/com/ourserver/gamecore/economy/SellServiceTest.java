package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.ourserver.gamecore.economy.EconomyTestDatabase.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GC-204: sales on a real migrated SQLite file, through the real wallet service. */
class SellServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final UUID SELLER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final Reason REASON = Reason.of("market.sell");
    // Iron: B = 150, T = 100k, wide floor and ceiling. Bone meal: so cheap that one item pays 0.
    private static final PriceCurve IRON = new PriceCurve(new BigDecimal("150"), 100_000,
            new BigDecimal("0.000001"), new BigDecimal("1000000"));
    private static final PriceCurve GOLD = new PriceCurve(new BigDecimal("300"), 50_000,
            new BigDecimal("30"), new BigDecimal("600"));
    private static final PriceCurve CHEAP = new PriceCurve(new BigDecimal("0.001"), 100,
            new BigDecimal("0.001"), new BigDecimal("0.001"));

    @TempDir
    Path tempDir;

    private EconomyTestDatabase db;
    private EconomyServices economy;
    private SellService sales;

    @BeforeEach
    void open() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        db.addPlayer(SELLER);
        // Wallets are made at login (MS-63), so the seller has one before selling.
        db.exec("INSERT INTO wallets VALUES ('" + SELLER + "', 0, 1, 1)");
        economy = EconomyServices.create(db.database, EconomySettings.parse(0L), new MarketSettings(Map.of(
                MarketResource.IRON, IRON, MarketResource.GOLD, GOLD, MarketResource.BONE_MEAL, CHEAP)),
                CLOCK, EconomyTestDatabase.LOGGER);
        sales = economy.sales();
    }

    @AfterEach
    void close() {
        db.close();
    }

    @Test
    void aSalePaysTheIntegralAndRecordsSupply() throws Exception {
        SaleResult result = await(sales.sell(TransactionId.of("s1"), SELLER, Map.of(MarketResource.IRON, 100_000L), REASON));

        // V = 0: 2BT ln(200k / 100k) = 30,000,000 x ln 2 = 20,794,415.4 minor.
        SaleResult.Sold sold = assertInstanceOf(SaleResult.Sold.class, result);
        assertEquals(Money.ofMinor(20_794_415), sold.total());
        assertEquals(Map.of(MarketResource.IRON, sold.total()), sold.parts());
        assertEquals("MINT", sold.entry().type().code());
        assertEquals(REASON, sold.entry().reason());
        assertEquals(sold.total(), balance());
        assertEquals(100_000L, await(economy.marketSupply().recentVolume(MarketResource.IRON)));
        assertEquals(0, db.walletsOutOfBalance());
        assertEquals(0, db.supplyDifference());
    }

    @Test
    void theNextSalePaysLessBecauseVMoved() throws Exception {
        Money first = sold("s1", Map.of(MarketResource.IRON, 100_000L)).total();
        Money second = sold("s2", Map.of(MarketResource.IRON, 100_000L)).total();

        // V = 100k: 30,000,000 x ln 1.5 = 12,163,953.24 (the GDD example).
        assertEquals(Money.ofMinor(12_163_953), second);
        assertTrue(second.compareTo(first) < 0);
    }

    @Test
    void oneSaleOfTwoResourcesIsOneLedgerEntryAndTwoSupplyRows() throws Exception {
        SaleResult.Sold sold = sold("s1", Map.of(MarketResource.IRON, 640L, MarketResource.GOLD, 64L));

        assertEquals(sold.total(), sold.parts().get(MarketResource.IRON).plus(sold.parts().get(MarketResource.GOLD)));
        assertEquals(List.of("1"), db.queryStrings("SELECT count(*) FROM ledger_entries"));
        assertEquals(List.of("gold|64", "iron|640"),
                db.queryStrings("SELECT resource || '|' || raw_quantity FROM market_sales ORDER BY resource"));
    }

    @Test
    void retryingTheSameTransactionIdNeverPaysTwice() throws Exception {
        SaleResult.Sold sold = sold("s1", Map.of(MarketResource.IRON, 1_000L));

        SaleResult again = await(sales.sell(TransactionId.of("s1"), SELLER, Map.of(MarketResource.IRON, 1_000L), REASON));

        assertEquals(sold.entry(), assertInstanceOf(SaleResult.AlreadySold.class, again).entry());
        assertEquals(sold.total(), balance());
        assertEquals(1_000L, await(economy.marketSupply().recentVolume(MarketResource.IRON)));
    }

    @Test
    void terminalReservationReplayedAfterRestartPaysOnceAndTracksSupplyOnce() throws Exception {
        var id = TransactionId.of("terminal:" + UUID.randomUUID());
        var stock = Map.of(MarketResource.IRON, 64L);
        var reason = Reason.of("terminal.sell");
        var paid = assertInstanceOf(SaleResult.Sold.class, await(sales.sell(id, SELLER, stock, reason)));

        db = db.restart();
        economy = EconomyServices.create(db.database, EconomySettings.parse(0L),
                new MarketSettings(Map.of(MarketResource.IRON, IRON)), CLOCK, EconomyTestDatabase.LOGGER);
        var replay = await(economy.sales().sell(TransactionId.of(id.value()), SELLER, stock, reason));

        assertEquals(paid.entry(), assertInstanceOf(SaleResult.AlreadySold.class, replay).entry());
        assertEquals(paid.total(), balance());
        assertEquals(64L, await(economy.marketSupply().recentVolume(MarketResource.IRON)));
    }

    @Test
    void refusalsWriteNothing() throws Exception {
        assertRejected(SaleRejection.NOTHING_TO_SELL, sales.sell(TransactionId.of("a"), SELLER, Map.of(), REASON));
        assertRejected(SaleRejection.NOTHING_TO_SELL,
                sales.sell(TransactionId.of("b"), SELLER, Map.of(MarketResource.IRON, 0L), REASON));
        assertRejected(SaleRejection.TOO_SMALL,
                sales.sell(TransactionId.of("c"), SELLER, Map.of(MarketResource.BONE_MEAL, 1L), REASON));
        assertRejected(SaleRejection.WALLET, sales.sell(TransactionId.of("d"), UUID.randomUUID(),
                Map.of(MarketResource.IRON, 10L), REASON));

        assertEquals(List.of("0"), db.queryStrings("SELECT count(*) FROM ledger_entries"));
        assertEquals(List.of("0"), db.queryStrings("SELECT count(*) FROM market_sales"));
    }

    @Test
    void aResourceWithoutACurveIsNotBought() throws Exception {
        SellService ironOnly = EconomyServices.create(db.database, EconomySettings.parse(0L),
                new MarketSettings(Map.of(MarketResource.IRON, IRON)), CLOCK, EconomyTestDatabase.LOGGER).sales();

        assertTrue(ironOnly.buys(MarketResource.IRON));
        assertTrue(!ironOnly.buys(MarketResource.GOLD));
        assertRejected(SaleRejection.NOT_BOUGHT, ironOnly.sell(TransactionId.of("g"), SELLER,
                Map.of(MarketResource.IRON, 1L, MarketResource.GOLD, 1L), REASON));
        assertEquals(List.of("0"), db.queryStrings("SELECT count(*) FROM ledger_entries"));
    }

    @Test
    void aQuoteDoesNotChangeTheMarket() throws Exception {
        SellService ironOnly = EconomyServices.create(db.database, EconomySettings.parse(0L),
                new MarketSettings(Map.of(MarketResource.IRON, IRON)), CLOCK, EconomyTestDatabase.LOGGER).sales();

        SaleQuote quote = await(ironOnly.quote(Map.of(MarketResource.IRON, 100_000L, MarketResource.GOLD, 5L)));

        assertEquals(Money.ofMinor(20_794_415), quote.total());
        assertEquals(java.util.Set.of(MarketResource.GOLD), quote.notBought());
        assertEquals(0L, await(economy.marketSupply().recentVolume(MarketResource.IRON)));
        assertEquals(quote.total(), sold("s1", Map.of(MarketResource.IRON, 100_000L)).total());
    }

    @Test
    void concurrentSalesNeverShareAVolumeRange() throws Exception {
        int sellers = 20;
        long each = 5_000;
        List<CompletableFuture<SaleResult>> futures = new ArrayList<>();
        for (int i = 0; i < sellers; i++) {
            futures.add(sales.sell(TransactionId.of("c" + i), SELLER, Map.of(MarketResource.IRON, each), REASON));
        }
        long paid = 0;
        for (CompletableFuture<SaleResult> future : futures) {
            paid += assertInstanceOf(SaleResult.Sold.class, await(future)).total().minor();
        }

        // Back to back, the sales cover 0..100k exactly once: the same as one sale, less up to 1 minor
        // of rounding per sale. Reusing a range would pay noticeably more.
        long oneSale = PricingEngine.toMoney(IRON.gross(0, sellers * each)).minor();
        assertTrue(paid <= oneSale && paid >= oneSale - sellers, "paid " + paid + ", one sale " + oneSale);
        assertEquals(sellers * each, await(economy.marketSupply().recentVolume(MarketResource.IRON)));
        assertEquals(Money.ofMinor(paid), balance());
    }

    private SaleResult.Sold sold(String id, Map<MarketResource, Long> quantities) throws Exception {
        return assertInstanceOf(SaleResult.Sold.class, await(sales.sell(TransactionId.of(id), SELLER, quantities, REASON)));
    }

    private Money balance() throws Exception {
        return await(economy.wallets().wallet(SELLER)).orElseThrow().balance();
    }

    private static void assertRejected(SaleRejection expected, CompletableFuture<SaleResult> future) throws Exception {
        assertEquals(expected, assertInstanceOf(SaleResult.Rejected.class, await(future)).reason());
    }
}
