package com.ourserver.gamecore.economy;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EconomySettingsTest {

    private static final long MAX_MINOR = 1_000_000_000_000_000L;

    @Test
    void aMissingKeyMeansNoStartingBalance() {
        EconomySettings settings = EconomySettings.parse(null);
        assertEquals(0, settings.startingBalanceMinor());
        assertEquals(Money.ZERO, settings.startingBalance());
    }

    @Test
    void wholeMinorUnitsFromZeroToTheLimitAreAccepted() {
        assertEquals(0, EconomySettings.parse(0).startingBalanceMinor());
        assertEquals(1, EconomySettings.parse(1).startingBalanceMinor());
        assertEquals(100, EconomySettings.parse(100).startingBalanceMinor());
        assertEquals(250, EconomySettings.parse(250L).startingBalanceMinor());
        assertEquals(MAX_MINOR, EconomySettings.parse(MAX_MINOR).startingBalanceMinor());
        assertEquals(Money.MAX_MINOR, MAX_MINOR);
    }

    @Test
    void theValueIsInMinorUnitsNotCoins() {
        // 100 minor is one coin; the setting is never scaled.
        EconomySettings settings = EconomySettings.parse(100);
        assertEquals(Money.ofMinor(100), settings.startingBalance());
        assertEquals("1.00", settings.startingBalance().format());
        assertEquals("0.01", EconomySettings.parse(1).startingBalance().format());
    }

    @Test
    void outOfRangeIsRefused() {
        for (Object value : new Object[] {-1, -1L, Integer.MIN_VALUE, Long.MIN_VALUE, MAX_MINOR + 1, Long.MAX_VALUE,
                new BigInteger("9223372036854775808"), new BigInteger("-9223372036854775809")}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> EconomySettings.parse(value));
            assertTrue(e.getMessage().startsWith("economy.starting-balance-minor must be between 0 and " + MAX_MINOR),
                    e.getMessage());
            assertTrue(e.getMessage().endsWith("got: " + value), e.getMessage());
        }
    }

    @Test
    void anythingButAWholeNumberIsRefused() {
        for (Object value : new Object[] {1.5, 100.0, 0.0, 1.5f, "100", "abc", "", true, List.of(100), Map.of("minor", 100),
                (short) 100, (byte) 1}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> EconomySettings.parse(value));
            assertTrue(e.getMessage().startsWith("economy.starting-balance-minor must be a whole number of minor units"),
                    e.getMessage());
            assertTrue(e.getMessage().contains("(" + value.getClass().getSimpleName() + ")"), e.getMessage());
        }
    }

    @Test
    void valuesAreReadAsYamlGivesThem() {
        assertEquals(MAX_MINOR, parseYaml("1000000000000000").startingBalanceMinor());
        assertEquals(0, parseYaml("0").startingBalanceMinor());
        assertEquals(0, EconomySettings.parse(yaml("other: 1").get(EconomySettings.STARTING_BALANCE_KEY))
                .startingBalanceMinor());
        for (String text : new String[] {"1000000000000001", "-1", "1.5", "100.0", "'100'", "1e3", "99999999999999999999",
                "true"}) {
            assertThrows(IllegalArgumentException.class, () -> parseYaml(text), text);
        }
    }

    @Test
    void anEmptyYamlValueReadsLikeAMissingKey() {
        // Bukkit drops keys whose value is null, so "starting-balance-minor:" with nothing after it
        // cannot be told apart from a missing key and also means the default.
        assertEquals(0, parseYaml("").startingBalanceMinor());
        assertEquals(0, parseYaml("~").startingBalanceMinor());
    }

    @Test
    void anInvalidValueIsNeverReplacedByTheDefault() {
        // Unlike a missing key, a wrong value stops startup instead of quietly meaning 0.
        for (Object value : new Object[] {-5, "0", 0.0}) {
            assertThrows(IllegalArgumentException.class, () -> EconomySettings.parse(value));
        }
    }

    @Test
    void theRecordChecksItsOwnRange() {
        assertEquals(MAX_MINOR, new EconomySettings(MAX_MINOR).startingBalanceMinor());
        assertThrows(IllegalArgumentException.class, () -> new EconomySettings(-1));
        assertThrows(IllegalArgumentException.class, () -> new EconomySettings(MAX_MINOR + 1));
    }

    private static EconomySettings parseYaml(String value) {
        YamlConfiguration config = yaml("economy:\n  starting-balance-minor: " + value);
        return EconomySettings.parse(config.get(EconomySettings.STARTING_BALANCE_KEY));
    }

    private static YamlConfiguration yaml(String text) {
        return YamlConfiguration.loadConfiguration(new StringReader(text));
    }
}
