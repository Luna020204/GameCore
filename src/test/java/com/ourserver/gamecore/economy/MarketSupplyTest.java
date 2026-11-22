package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.compression.CompressionResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static com.ourserver.gamecore.economy.EconomyTestDatabase.await;
import static com.ourserver.gamecore.economy.EconomyTestDatabase.rootFailure;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GC-202: the 24-hour supply, on a real migrated SQLite file. */
class MarketSupplyTest {

    private static final long NOW = Instant.parse("2026-11-20T12:00:00Z").toEpochMilli();
    private static final long DAY = Duration.ofHours(24).toMillis();
    private static final UUID PLAYER = UUID.fromString("11111111-1111-4111-8111-111111111111");

    @TempDir
    Path tempDir;

    private EconomyTestDatabase db;
    private final SqliteMarketSupplyRepository repository = new SqliteMarketSupplyRepository();
    private int nextTransaction;

    @BeforeEach
    void open() throws Exception {
        db = EconomyTestDatabase.open(tempDir);
        db.addPlayer(PLAYER);
        db.exec("INSERT INTO wallets VALUES ('" + PLAYER + "', 0, 1, 1)");
    }

    @AfterEach
    void close() {
        db.close();
    }

    @Test
    void noSalesIsZero() throws Exception {
        assertEquals(0, supplyAt(NOW).recentVolume(MarketResource.IRON).get());
    }

    @Test
    void salesInTheLast24HoursAddUpPerResource() throws Exception {
        sell(MarketResource.IRON, 640, NOW - 1000);
        sell(MarketResource.IRON, 64, NOW - DAY + 1);
        sell(MarketResource.GOLD, 9, NOW);

        assertEquals(704, await(supplyAt(NOW).recentVolume(MarketResource.IRON)));
        assertEquals(9, await(supplyAt(NOW).recentVolume(MarketResource.GOLD)));
        assertEquals(0, await(supplyAt(NOW).recentVolume(MarketResource.BONE_MEAL)));
    }

    @Test
    void aSaleExactly24HoursOldNoLongerCounts() throws Exception {
        sell(MarketResource.IRON, 100, NOW - DAY);
        sell(MarketResource.IRON, 5, NOW - DAY + 1);

        assertEquals(5, await(supplyAt(NOW).recentVolume(MarketResource.IRON)));
        assertEquals(0, await(supplyAt(NOW + 1).recentVolume(MarketResource.IRON)));
    }

    @Test
    void salesDropOutAsTimePasses() throws Exception {
        sell(MarketResource.IRON, 100, NOW);

        assertEquals(100, await(supplyAt(NOW + DAY - 1).recentVolume(MarketResource.IRON)));
        assertEquals(0, await(supplyAt(NOW + DAY).recentVolume(MarketResource.IRON)));
    }

    @Test
    void supplySurvivesARestart() throws Exception {
        sell(MarketResource.BONE_MEAL, 576, NOW - 60_000);

        db = db.restart();

        assertEquals(576, await(supplyAt(NOW).recentVolume(MarketResource.BONE_MEAL)));
    }

    @Test
    void recordAndVolumeShareTheCallersTransaction() throws Exception {
        MarketSupply supply = supplyAt(NOW);
        TransactionId id = paidTransaction();

        long[] before = new long[1];
        long after = db.inTransaction(connection -> {
            before[0] = supply.volumeAt(connection, MarketResource.IRON, NOW);
            supply.record(connection, new MarketSale(id, MarketResource.IRON, 576, NOW));
            return supply.volumeAt(connection, MarketResource.IRON, NOW);
        });

        assertEquals(0, before[0]);
        assertEquals(576, after);
    }

    @Test
    void aFailedTransactionRecordsNothing() throws Exception {
        MarketSupply supply = supplyAt(NOW);
        TransactionId id = paidTransaction();

        assertThrows(Exception.class, () -> db.inTransaction(connection -> {
            supply.record(connection, new MarketSale(id, MarketResource.IRON, 576, NOW));
            throw new IllegalStateException("payout failed");
        }));

        assertEquals(0, await(supply.recentVolume(MarketResource.IRON)));
    }

    @Test
    void theLargestRawQuantityIsStoredAndTheSameResourceTwiceIsRefused() throws Exception {
        TransactionId id = paidTransaction();
        db.submit(connection -> {
            repository.record(connection, new MarketSale(id, MarketResource.IRON, MarketSale.MAX_RAW_QUANTITY, NOW));
            return null;
        });

        assertEquals(MarketSale.MAX_RAW_QUANTITY, await(supplyAt(NOW).recentVolume(MarketResource.IRON)));
        Throwable failure = rootFailure(db.database.submit(connection -> {
            repository.record(connection, new MarketSale(id, MarketResource.IRON, 1, NOW));
            return null;
        }));
        assertTrue(failure.getMessage().contains("UNIQUE"), failure.getMessage());
    }

    @Test
    void aSaleWithoutAPaidLedgerEntryIsRefused() {
        Throwable failure = rootFailure(db.database.submit(connection -> {
            repository.record(connection, new MarketSale(TransactionId.of("unpaid"), MarketResource.IRON, 1, NOW));
            return null;
        }));

        assertTrue(failure.getMessage().contains("FOREIGN KEY"), failure.getMessage());
    }

    @Test
    void windowStartIs24HoursBeforeNow() {
        assertEquals(NOW - DAY, MarketSupply.windowStart(NOW));
        assertEquals(Duration.ofHours(24), MarketSupply.WINDOW);
    }

    // --- MarketSale and MarketResource ---

    @Test
    void marketSaleRejectsBadValues() {
        TransactionId id = TransactionId.of("t");

        assertThrows(IllegalArgumentException.class, () -> new MarketSale(id, MarketResource.IRON, 0, NOW));
        assertThrows(IllegalArgumentException.class,
                () -> new MarketSale(id, MarketResource.IRON, MarketSale.MAX_RAW_QUANTITY + 1, NOW));
        assertThrows(IllegalArgumentException.class, () -> new MarketSale(id, MarketResource.IRON, 1, -1));
        assertThrows(NullPointerException.class, () -> new MarketSale(null, MarketResource.IRON, 1, NOW));
        assertThrows(NullPointerException.class, () -> new MarketSale(id, null, 1, NOW));
    }

    @Test
    void resourceCodesAreStableAndMatchCompressionIdNames() {
        assertEquals("iron", MarketResource.IRON.code());
        assertEquals("gold", MarketResource.GOLD.code());
        assertEquals("bone_meal", MarketResource.BONE_MEAL.code());
        for (MarketResource resource : MarketResource.values()) {
            assertEquals(resource.code(), CompressionResource.valueOf(resource.name()).idName(), resource.name());
            assertEquals(resource, MarketResource.fromCode(resource.code()).orElseThrow());
        }
        assertTrue(MarketResource.fromCode("emerald").isEmpty());
    }

    @Test
    void economyServicesHandOutOneMarketSupply() {
        EconomyServices services = EconomyServices.create(db.database, EconomySettings.parse(0L),
                Clock.systemUTC(), EconomyTestDatabase.LOGGER);

        assertTrue(services.marketSupply() == services.marketSupply());
    }

    // --- helpers ---

    private MarketSupply supplyAt(long now) {
        return new MarketSupply(db.database, repository, Clock.fixed(Instant.ofEpochMilli(now), ZoneOffset.UTC));
    }

    private void sell(MarketResource resource, long rawQuantity, long soldAt) throws Exception {
        TransactionId id = paidTransaction();
        db.submit(connection -> {
            repository.record(connection, new MarketSale(id, resource, rawQuantity, soldAt));
            return null;
        });
    }

    // A MINT ledger entry, the payout every recorded sale needs.
    private TransactionId paidTransaction() throws Exception {
        String id = "sale-" + nextTransaction++;
        db.exec("INSERT INTO ledger_entries (transaction_id, type, from_uuid, to_uuid, amount_minor, reason,"
                + " from_balance_after, to_balance_after, created_at) VALUES ('" + id + "', 'MINT', NULL, '"
                + PLAYER + "', 1, 'test.sale', NULL, 1, 1)");
        return TransactionId.of(id);
    }
}
