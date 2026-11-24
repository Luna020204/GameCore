package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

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

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "0 | $0",
            "100 | $1",
            "10000 | $100",
            "25000 | $250",
            "100000 | $1,000",
            "125000 | $1,250",
            "150000 | $1,500",
            "1000000000000000 | $10,000,000,000,000",
    })
    void wholeDollarsLeaveOutTheCents(long minor, String shown) {
        assertEquals(shown, Money.ofMinor(minor).display());
        assertEquals(shown, Money.display(minor));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "1 | $0.01",
            "5 | $0.05",
            "25 | $0.25",
            "50 | $0.50",
            "1250 | $12.50",
            "7550 | $75.50",
            "99999 | $999.99",
            "100001 | $1,000.01",
            "125010 | $1,250.10",
            "123456789 | $1,234,567.89",
            "999999999999999 | $9,999,999,999,999.99",
    })
    void centsAreShownExactlyWithTwoDecimals(long minor, String shown) {
        assertEquals(shown, Money.ofMinor(minor).display());
        assertEquals(shown, Money.display(minor));
    }

    @Test
    void negativeAndSignedAmountsUseTheSameForm() {
        assertEquals("-$75.50", Money.display(-7550));
        assertEquals("-$1,500", Money.display(-150_000));
        assertEquals("-$0.01", Money.display(-1));
        assertEquals("+$100", Money.displaySigned(10_000));
        assertEquals("+$121.50", Money.displaySigned(12_150));
        assertEquals("-$0.05", Money.displaySigned(-5));
        assertEquals("-$75.50", Money.displaySigned(-7550));
        assertEquals("$0", Money.displaySigned(0));
        assertEquals("$92,233,720,368,547,758.07", Money.display(Long.MAX_VALUE), "above Money's limit, for reports");
        assertEquals("-$92,233,720,368,547,758.08", Money.display(Long.MIN_VALUE));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "3.98 | $0.0398",
            "1.234567 | $0.0123",
            "0.01 | $0.0001",
            "0.005 | $0.0001",
            "125 | $1.25",
            "150 | $1.50",
            "25000 | $250",
            "123456 | $1,234.56",
            "12345678.9 | $123,456.789",
            "0 | $0",
    })
    void pricesPerItemKeepUpToFourDecimals(String minor, String shown) {
        assertEquals(shown, Money.displayRate(new BigDecimal(minor)));
    }

    @Test
    void aTinyPricePerItemNeverReadsAsZero() {
        assertEquals("<$0.0001", Money.displayRate(new BigDecimal("0.004")));
        assertEquals("<$0.0001", Money.displayRate(new BigDecimal("0.0000001")));
        assertEquals("$0.0001", Money.displayRate(new BigDecimal("0.005")), "half up at the fourth decimal");
    }

    @Test
    void displayingChangesNeitherTheAmountNorTheStoredForm() {
        Money amount = Money.parse("1250.00");
        assertEquals("$1,250", amount.display());
        assertEquals(125_000, amount.minor(), "100 minor units are still $1");
        assertEquals(100, Money.MINOR_PER_COIN);
        assertEquals("1250.00", amount.format(), "logs and typed amounts keep the plain form parse() reads");
        assertEquals(amount, Money.parse(amount.format()));
        assertEquals(Money.ofMinor(1250), Money.parse("12.50"), "amounts are not forced to whole dollars");
        assertEquals("$12.50", Money.parse("12.50").display());
        assertThrows(IllegalArgumentException.class, () -> Money.parse(amount.display()),
                "admins still type amounts without $ or commas");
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
