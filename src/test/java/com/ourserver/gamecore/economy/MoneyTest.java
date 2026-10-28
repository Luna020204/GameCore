package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MoneyTest {

    @Test
    void zeroAndTheLimitAreAllowed() {
        assertTrue(Money.ofMinor(0).isZero());
        assertSame(Money.ZERO, Money.ofMinor(0));
        assertEquals(1_000_000_000_000_000L, Money.ofMinor(Money.MAX_MINOR).minor());
    }

    @Test
    void negativeAndAboveTheLimitAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> Money.ofMinor(-1));
        assertThrows(IllegalArgumentException.class, () -> Money.ofMinor(Long.MIN_VALUE));
        assertThrows(IllegalArgumentException.class, () -> Money.ofMinor(Money.MAX_MINOR + 1));
        assertThrows(IllegalArgumentException.class, () -> Money.ofMinor(Long.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> new Money(-1));
    }

    @ParameterizedTest
    @CsvSource({
            "0, 0",
            "12, 1200",
            "12.5, 1250",
            "12.34, 1234",
            "0.05, 5",
            "007.10, 710",
            "10000000000000, 1000000000000000",
            "10000000000000.00, 1000000000000000",
    })
    void parseReadsCoinsWithUpToTwoDecimals(String text, long minor) {
        assertEquals(minor, Money.parse(text).minor());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "1.234", "-1", "+1", "1,000", "1 000", " 1", "1 ", ".5", "5.", "1e3", "1E3",
            "0x10", "NaN", "Infinity", "１２", "10000000000000.01", "99999999999999", "123456789012345"})
    void parseRefusesAnythingElse(String text) {
        assertThrows(IllegalArgumentException.class, () -> Money.parse(text));
    }

    @Test
    void parseRefusesNull() {
        assertThrows(NullPointerException.class, () -> Money.parse(null));
    }

    @ParameterizedTest
    @CsvSource({"0, 0.00", "5, 0.05", "50, 0.50", "1234, 12.34", "1000000000000000, 10000000000000.00"})
    void formatShowsTwoDecimals(long minor, String text) {
        assertEquals(text, Money.ofMinor(minor).format());
        assertEquals(Money.ofMinor(minor), Money.parse(text));
    }

    @Test
    void plusAndMinusStayInRange() {
        assertEquals(Money.ofMinor(300), Money.ofMinor(100).plus(Money.ofMinor(200)));
        assertEquals(Money.ofMinor(100), Money.ofMinor(300).minus(Money.ofMinor(200)));
        assertEquals(Money.ZERO, Money.ofMinor(300).minus(Money.ofMinor(300)));
        assertEquals(Money.ofMinor(Money.MAX_MINOR), Money.ofMinor(Money.MAX_MINOR - 1).plus(Money.ofMinor(1)));

        assertThrows(IllegalArgumentException.class, () -> Money.ofMinor(Money.MAX_MINOR).plus(Money.ofMinor(1)));
        assertThrows(IllegalArgumentException.class, () -> Money.ofMinor(1).minus(Money.ofMinor(2)));
        assertThrows(NullPointerException.class, () -> Money.ZERO.plus(null));
    }

    @Test
    void amountsCompareByValue() {
        assertTrue(Money.ofMinor(1).compareTo(Money.ofMinor(2)) < 0);
        assertEquals(0, Money.parse("1.00").compareTo(Money.ofMinor(100)));
    }
}
