package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GC-203: the price function and its exact integral, plus the logarithm behind it. */
class PriceCurveTest {

    // GDD 3.2 example: iron, B = $1.50 = 150 minor, T = 100k. Floor and ceiling far away, so the
    // whole sale stays on the unclamped curve.
    private static final PriceCurve WIDE = curve("150", 100_000, "0.000001", "1000000");

    @Test
    void gddExamplePays121639Coins53() {
        // V = 100k, q = 100k: 2BT ln((T+V+q)/(T+V)) = 30,000,000 x ln 1.5 = 12,163,953.24 minor.
        BigDecimal gross = WIDE.gross(100_000, 100_000);

        assertEquals(new BigDecimal("12163953.24"), gross.setScale(2, RoundingMode.DOWN));
        assertEquals(Money.parse("121639.53"), PricingEngine.toMoney(gross));
    }

    @Test
    void priceIsTwoBWithNoSalesAndBAtTheThreshold() {
        assertEquals(0, WIDE.priceAt(0).compareTo(new BigDecimal("300")));
        assertEquals(0, WIDE.priceAt(100_000).compareTo(new BigDecimal("150")));
        assertEquals(0, WIDE.priceAt(300_000).compareTo(new BigDecimal("75")));
    }

    @Test
    void priceIsClampedBetweenFloorAndCeiling() {
        PriceCurve clamped = curve("150", 100_000, "50", "200");

        assertEquals(0, clamped.priceAt(0).compareTo(new BigDecimal("200")), "2B = 300 is above the ceiling");
        assertEquals(0, clamped.priceAt(100_000).compareTo(new BigDecimal("150")));
        assertEquals(0, clamped.priceAt(10_000_000).compareTo(new BigDecimal("50")), "far below the floor");
    }

    @Test
    void aSaleEntirelyAtTheCeilingPaysCeilingTimesQuantity() {
        PriceCurve clamped = curve("150", 100_000, "50", "200");
        // P >= 200 while 30,000,000 / (100,000 + x) >= 200, that is x <= 50,000.

        assertEquals(0, clamped.gross(0, 50_000).compareTo(new BigDecimal("10000000")));
    }

    @Test
    void aSaleEntirelyAtTheFloorPaysFloorTimesQuantity() {
        PriceCurve clamped = curve("150", 100_000, "50", "200");
        // P <= 50 once x >= 500,000.

        assertEquals(0, clamped.gross(500_000, 1_000).compareTo(new BigDecimal("50000")));
        assertEquals(0, clamped.gross(9_000_000, 7).compareTo(new BigDecimal("350")));
    }

    @Test
    void aSaleAcrossAllThreeRegionsAddsTheirAreas() {
        PriceCurve clamped = curve("150", 100_000, "50", "200");
        // 0..50k at 200, 50k..500k on the curve (30,000,000 x ln(600k / 150k)), 500k..600k at 50.
        BigDecimal expected = new BigDecimal("10000000")
                .add(new BigDecimal("30000000").multiply(DecimalMath.ln(new BigDecimal("4"))))
                .add(new BigDecimal("5000000"));

        assertClose(expected, clamped.gross(0, 600_000));
    }

    @Test
    void splittingASalePaysTheSame() {
        PriceCurve clamped = curve("150", 100_000, "50", "200");
        long[][] splits = {{0, 10, 20}, {40_000, 20_000, 5}, {499_990, 5, 100}, {123_456, 789, 1_000_000}};
        for (long[] split : splits) {
            long volume = split[0];
            long first = split[1];
            long second = split[2];
            assertClose(clamped.gross(volume, first + second),
                    clamped.gross(volume, first).add(clamped.gross(volume + first, second)));
        }
    }

    @Test
    void moreSupplyPaysLessForTheSameQuantity() {
        BigDecimal earlier = WIDE.gross(0, 1_000);
        BigDecimal later = WIDE.gross(200_000, 1_000);

        assertTrue(later.compareTo(earlier) < 0);
    }

    @Test
    void grossIsBetweenFloorAndCeilingTimesQuantity() {
        PriceCurve clamped = curve("2", 500_000, "0.2", "4");
        BigDecimal gross = clamped.gross(1_000_000, 576);

        assertTrue(gross.compareTo(new BigDecimal("0.2").multiply(BigDecimal.valueOf(576))) >= 0);
        assertTrue(gross.compareTo(new BigDecimal("4").multiply(BigDecimal.valueOf(576))) <= 0);
    }

    @Test
    void hugeVolumesAndQuantitiesDoNotOverflow() {
        PriceCurve clamped = curve("150", 100_000, "50", "200");

        assertEquals(0, clamped.gross(Long.MAX_VALUE / 2, 1_000_000_000_000L)
                .compareTo(new BigDecimal("50000000000000")));
    }

    @Test
    void invalidCurvesAndArgumentsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> curve("0", 1, "1", "1"));
        assertThrows(IllegalArgumentException.class, () -> curve("1", 0, "1", "1"));
        assertThrows(IllegalArgumentException.class, () -> curve("1", 1, "0", "1"));
        assertThrows(IllegalArgumentException.class, () -> curve("1", 1, "2", "1"));
        assertThrows(IllegalArgumentException.class, () -> WIDE.priceAt(-1));
        assertThrows(IllegalArgumentException.class, () -> WIDE.gross(-1, 1));
        assertThrows(IllegalArgumentException.class, () -> WIDE.gross(0, 0));
    }

    @Test
    void lnMatchesKnownValues() {
        assertClose(new BigDecimal("0.69314718055994530941723212145817656807550013436026"),
                DecimalMath.ln(new BigDecimal("2")));
        assertClose(new BigDecimal("2.30258509299404568401799145468436420760110148862877"),
                DecimalMath.ln(BigDecimal.TEN));
        assertClose(new BigDecimal("-0.69314718055994530941723212145817656807550013436026"),
                DecimalMath.ln(new BigDecimal("0.5")));
        assertEquals(0, DecimalMath.ln(BigDecimal.ONE).compareTo(BigDecimal.ZERO));
        assertThrows(IllegalArgumentException.class, () -> DecimalMath.ln(BigDecimal.ZERO));
    }

    private static PriceCurve curve(String base, long threshold, String floor, String ceiling) {
        return new PriceCurve(new BigDecimal(base), threshold, new BigDecimal(floor), new BigDecimal(ceiling));
    }

    // Equal to far below one millionth of a minor unit.
    private static void assertClose(BigDecimal expected, BigDecimal actual) {
        assertTrue(expected.subtract(actual).abs().compareTo(new BigDecimal("1e-20")) < 0,
                "expected " + expected + " but was " + actual);
    }
}
