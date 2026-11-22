package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GC-203: price curves read from config values, and the engine built on them. */
class MarketSettingsTest {

    private static final String IRON = "market.resources.iron.";

    @Test
    void noMarketSectionBuysNothing() {
        MarketSettings settings = MarketSettings.parse(path -> null);

        assertTrue(settings.curves().isEmpty());
        assertFalse(new PricingEngine(settings).buys(MarketResource.IRON));
        assertTrue(new PricingEngine(settings).settle(MarketResource.IRON, 0, 1).isEmpty());
    }

    @Test
    void aFullResourceSectionMakesACurve() {
        Map<String, Object> config = iron(150, 100_000, 15, 300);
        config.putAll(section("bone_meal", 2, 500_000, 0.2, 4));

        MarketSettings settings = MarketSettings.parse(config::get);

        assertEquals(new PriceCurve(new BigDecimal("150"), 100_000, new BigDecimal("15"), new BigDecimal("300")),
                settings.curve(MarketResource.IRON).orElseThrow());
        assertEquals(0, settings.curve(MarketResource.BONE_MEAL).orElseThrow().floorPrice()
                .compareTo(new BigDecimal("0.2")));
        assertTrue(settings.curve(MarketResource.GOLD).isEmpty());
    }

    @Test
    void decimalsFromYamlKeepTheirDecimalText() {
        // YAML reads 0.1 as a binary floating-point number; the decimal text "0.1" is what is used.
        Map<String, Object> config = iron(1.5, 10, 0.1, "2.25");

        PriceCurve curve = MarketSettings.parse(config::get).curve(MarketResource.IRON).orElseThrow();

        assertEquals(new BigDecimal("1.5"), curve.basePrice());
        assertEquals(new BigDecimal("0.1"), curve.floorPrice());
        assertEquals(new BigDecimal("2.25"), curve.ceilingPrice());
    }

    @Test
    void aPartialSectionIsAnError() {
        Map<String, Object> config = iron(150, 100_000, 15, 300);
        config.remove(IRON + "ceiling-price");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> MarketSettings.parse(config::get));
        assertEquals(IRON + "ceiling-price is missing", e.getMessage());
    }

    @Test
    void badValuesNameTheirPath() {
        assertMessage(IRON + "base-price must be a number", iron("cheap", 1, 1, 1));
        assertMessage(IRON + "base-price must be above 0", iron(0, 1, 1, 1));
        assertMessage(IRON + "floor-price must be above 0", iron(1, 1, -1, 1));
        assertMessage(IRON + "base-price has more than 6 decimal places", iron("0.0000001", 1, 1, 1));
        assertMessage(IRON + "threshold must be a whole number", iron(1, 1.5, 1, 1));
        assertMessage(IRON + "threshold must be a whole number", iron(1, "100", 1, 1));
        assertMessage(IRON + "threshold must be between 1 and", iron(1, 0, 1, 1));
        assertMessage(IRON + "base-price must be a number", iron(true, 1, 1, 1));
        assertMessage(IRON + "ceiling-price must be above 0 and at most", iron(1, 1, 1, BigInteger.TEN.pow(20)));
        assertMessage("market.resources.iron: Ceiling price 1 is below the floor 2", iron(1, 1, 2, 1));
    }

    @Test
    void curvesCannotBeChanged() {
        MarketSettings settings = MarketSettings.parse(iron(150, 100_000, 15, 300)::get);

        assertThrows(UnsupportedOperationException.class, () -> settings.curves().clear());
    }

    @Test
    void engineSettlesRoundingDownAndRefusesAmountsOverTheLimit() {
        PricingEngine engine = new PricingEngine(MarketSettings.parse(iron(150, 100_000, 15, 300)::get));

        // 2B = 300 = H, so the first item is a little under 300: 30,000,000 x ln(100,001 / 100,000) = 299.9985.
        assertEquals(Money.ofMinor(299), engine.settle(MarketResource.IRON, 0, 1).orElseThrow());
        assertEquals(0, engine.priceAt(MarketResource.IRON, 100_000).orElseThrow().compareTo(new BigDecimal("150")));
        assertEquals(Money.ofMinor(299), PricingEngine.toMoney(new BigDecimal("299.999999")));
        assertEquals(Money.ZERO, PricingEngine.toMoney(new BigDecimal("0.4")));
        assertThrows(IllegalArgumentException.class,
                () -> PricingEngine.toMoney(BigDecimal.valueOf(Money.MAX_MINOR).add(BigDecimal.ONE)));
    }

    @Test
    void economyServicesHandOutTheEngine() throws Exception {
        try (EconomyTestDatabase db = EconomyTestDatabase.open(java.nio.file.Files.createTempDirectory("gc203"))) {
            MarketSettings settings = MarketSettings.parse(iron(150, 100_000, 15, 300)::get);
            EconomyServices services = EconomyServices.create(db.database, EconomySettings.parse(0L), settings,
                    java.time.Clock.systemUTC(), EconomyTestDatabase.LOGGER);

            assertTrue(services.pricing() == services.pricing());
            assertTrue(services.pricing().buys(MarketResource.IRON));
            assertFalse(EconomyServices.create(db.database, EconomySettings.parse(0L), java.time.Clock.systemUTC(),
                    EconomyTestDatabase.LOGGER).pricing().buys(MarketResource.IRON));
        }
    }

    private static void assertMessage(String expectedStart, Map<String, Object> config) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> MarketSettings.parse(config::get));
        assertTrue(e.getMessage().startsWith(expectedStart), e.getMessage());
    }

    private static Map<String, Object> iron(Object base, Object threshold, Object floor, Object ceiling) {
        return section("iron", base, threshold, floor, ceiling);
    }

    private static Map<String, Object> section(String resource, Object base, Object threshold, Object floor, Object ceiling) {
        String prefix = "market.resources." + resource + ".";
        Map<String, Object> config = new HashMap<>();
        config.put(prefix + "base-price", base);
        config.put(prefix + "threshold", threshold);
        config.put(prefix + "floor-price", floor);
        config.put(prefix + "ceiling-price", ceiling);
        return config;
    }
}
