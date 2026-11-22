package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.ourserver.gamecore.economy.EconomyTestDatabase.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GC-206: the public market board, on a real migrated SQLite file. */
class MarketBoardTest {

    private static final long NOW = Instant.parse("2026-11-21T12:00:00Z").toEpochMilli();
    private static final long HOUR = Duration.ofHours(1).toMillis();
    private static final UUID SELLER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    // Iron: 2BT = 30,000,000, so P(V) = 30,000,000 / (100,000 + V), between 15 and 300.
    private static final PriceCurve IRON = new PriceCurve(new BigDecimal("150"), 100_000,
            new BigDecimal("15"), new BigDecimal("300"));

    @TempDir
    Path tempDir;

    private EconomyTestDatabase db;
    private final SqliteMarketSupplyRepository repository = new SqliteMarketSupplyRepository();
    private int nextSale;

    @BeforeEach
    void open() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        db.addPlayer(SELLER);
        db.exec("INSERT INTO wallets VALUES ('" + SELLER + "', 0, 1, 1)");
        // The board has watched iron for longer than a day, so its 24-hour change is known.
        sample(NOW - 30 * HOUR);
    }

    @AfterEach
    void close() {
        db.close();
    }

    @Test
    void onlyBoughtResourcesAreListed() throws Exception {
        assertEquals(List.of(), await(board(Map.of()).prices()));
        assertEquals(List.of(MarketResource.IRON),
                await(board(Map.of(MarketResource.IRON, IRON)).prices()).stream().map(MarketPrice::resource).toList());
    }

    @Test
    void withNoSalesThePriceIsSteadyAtItsTop() throws Exception {
        MarketPrice iron = await(board(Map.of(MarketResource.IRON, IRON)).prices()).getFirst();

        assertEquals(0, iron.priceNow().compareTo(new BigDecimal("300")));
        assertEquals(MarketPrice.Trend.STEADY, iron.trend());
        assertEquals("3.00", iron.coinsNow().toPlainString());
    }

    @Test
    void recentSalesPushThePriceDown() throws Exception {
        sell(100_000, NOW - HOUR);

        MarketPrice iron = await(board(Map.of(MarketResource.IRON, IRON)).prices()).getFirst();

        // Now V = 100k: P = 150. A day ago V = 0: P = 300.
        assertEquals(0, iron.priceNow().compareTo(new BigDecimal("150")));
        assertEquals(0, iron.priceDayAgo().compareTo(new BigDecimal("300")));
        assertEquals(new BigDecimal("-50.00"), iron.changePercent());
        assertEquals(MarketPrice.Trend.DOWN, iron.trend());
    }

    @Test
    void salesAgingOutLetThePriceRecover() throws Exception {
        sell(100_000, NOW - 30 * HOUR); // counted a day ago, gone now

        MarketPrice iron = await(board(Map.of(MarketResource.IRON, IRON)).prices()).getFirst();

        assertEquals(0, iron.priceNow().compareTo(new BigDecimal("300")));
        assertEquals(0, iron.priceDayAgo().compareTo(new BigDecimal("150")));
        assertEquals(new BigDecimal("100.00"), iron.changePercent());
        assertEquals(MarketPrice.Trend.UP, iron.trend());
    }

    @Test
    void lookingAtTheBoardChangesNothing() throws Exception {
        sell(1_000, NOW - HOUR);
        MarketBoard board = board(Map.of(MarketResource.IRON, IRON));

        await(board.prices());
        await(board.prices());

        assertEquals(List.of("1"), db.queryStrings("SELECT count(*) FROM market_sales"));
    }

    @Test
    void theChangeIsUnknownUntilADayOfPricesWasSampled() throws Exception {
        db.exec("DELETE FROM market_price_history");
        sell(100_000, NOW - HOUR);
        MarketBoard board = board(Map.of(MarketResource.IRON, IRON));

        MarketPrice fresh = await(board.prices()).getFirst();
        sample(NOW - 24 * HOUR + MarketPriceHistory.INTERVAL.toMillis() + 1);
        MarketPrice almost = await(board.prices()).getFirst();
        sample(NOW - 24 * HOUR + MarketPriceHistory.INTERVAL.toMillis());
        MarketPrice aDay = await(board.prices()).getFirst();

        assertEquals(MarketPrice.Trend.UNKNOWN, fresh.trend());
        assertEquals(0, fresh.priceNow().compareTo(new BigDecimal("150")), "the price itself is still shown");
        assertEquals(MarketPrice.Trend.UNKNOWN, almost.trend());
        assertEquals(MarketPrice.Trend.DOWN, aDay.trend());
    }

    @Test
    void sampledPricesAreWrittenPrunedAndRanged() throws Exception {
        db.exec("DELETE FROM market_price_history");
        sample(NOW - 31L * 24 * HOUR);
        sell(100_000, NOW - HOUR);
        Clock clock = Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC);
        MarketSupply supply = new MarketSupply(db.database, repository, clock);
        MarketPriceHistory history = new MarketPriceHistory(db.database, supply,
                new PricingEngine(new MarketSettings(Map.of(MarketResource.IRON, IRON))), clock);

        assertEquals(1, await(history.recordNow()));
        assertEquals(0, await(history.recordNow()), "one sample per resource and moment");

        assertEquals(List.of("iron|" + NOW + "|150|100000"), db.queryStrings(
                "SELECT resource || '|' || recorded_at || '|' || price_minor || '|' || volume FROM market_price_history"));
        sample(NOW - HOUR);
        assertEquals(List.of(new MarketPriceHistory.PriceRange(MarketResource.IRON, new BigDecimal("150"),
                new BigDecimal("300"), 2)), await(history.ranges(NOW - 2 * HOUR)));
    }

    @Test
    void anUnknownChangeIsShownAsADash() {
        MarketPrice unknown = new MarketPrice(MarketResource.IRON, new BigDecimal("150"), new BigDecimal("300"), false);

        assertEquals(MarketPrice.Trend.UNKNOWN, unknown.trend());
        assertEquals(MarketPrice.Trend.DOWN, new MarketPrice(MarketResource.IRON, new BigDecimal("150"),
                new BigDecimal("300")).trend());
    }

    @Test
    void priceLinesFormatAndValidate() {
        MarketPrice cheap = new MarketPrice(MarketResource.BONE_MEAL, new BigDecimal("3.9937"), new BigDecimal("4"));

        assertEquals("0.0399", cheap.coinsNow().toPlainString());
        assertEquals(new BigDecimal("-0.16"), cheap.changePercent());
        assertEquals(MarketPrice.Trend.DOWN, cheap.trend());
        assertEquals(MarketPrice.Trend.STEADY,
                new MarketPrice(MarketResource.IRON, new BigDecimal("299.9"), new BigDecimal("300")).trend());
        assertEquals("1.50", new MarketPrice(MarketResource.IRON, new BigDecimal("150"), new BigDecimal("150"))
                .coinsNow().toPlainString());
        assertThrows(IllegalArgumentException.class,
                () -> new MarketPrice(MarketResource.IRON, BigDecimal.ZERO, BigDecimal.ONE));
    }

    @Test
    void economyServicesHandOutOneBoard() {
        EconomyServices services = EconomyServices.create(db.database, EconomySettings.parse(0L), Clock.systemUTC(),
                EconomyTestDatabase.LOGGER);

        assertTrue(services.marketBoard() == services.marketBoard());
    }

    private MarketBoard board(Map<MarketResource, PriceCurve> curves) {
        Clock clock = Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC);
        MarketSupply supply = new MarketSupply(db.database, repository, clock);
        return new MarketBoard(db.database, supply, new PricingEngine(new MarketSettings(curves)), clock);
    }

    private void sample(long at) throws Exception {
        db.exec("INSERT INTO market_price_history VALUES ('iron', " + at + ", '300', 0)");
    }

    private void sell(long raw, long at) throws Exception {
        String id = "s" + nextSale++;
        db.exec("INSERT INTO ledger_entries (transaction_id, type, from_uuid, to_uuid, amount_minor, reason,"
                + " from_balance_after, to_balance_after, created_at) VALUES ('" + id + "', 'MINT', NULL, '"
                + SELLER + "', 1, 'test.sale', NULL, 1, 1)");
        db.submit(connection -> {
            repository.record(connection, new MarketSale(TransactionId.of(id), MarketResource.IRON, raw, at));
            return null;
        });
    }
}
