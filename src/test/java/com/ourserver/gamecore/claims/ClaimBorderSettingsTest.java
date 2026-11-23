package com.ourserver.gamecore.claims;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** MS-107: {@code claims.border} settings from config.yml. */
class ClaimBorderSettingsTest {

    @Test
    void missingKeysUseTheDefaults() {
        ClaimBorderSettings settings = ClaimBorderSettings.parse(key -> null);

        assertEquals(ClaimBorderSettings.defaults(), settings);
        assertEquals(10, settings.periodTicks());
        assertEquals(48, settings.radius());
    }

    @Test
    void givenValuesAreUsed() {
        Map<String, Object> config = Map.of(ClaimBorderSettings.PERIOD_KEY, 20, ClaimBorderSettings.RADIUS_KEY, 96L);

        assertEquals(new ClaimBorderSettings(20, 96), ClaimBorderSettings.parse(config::get));
    }

    @Test
    void valuesOutsideTheirRangeAreRefusedWithTheKeyInTheMessage() {
        assertMessageNames(ClaimBorderSettings.PERIOD_KEY, Map.of(ClaimBorderSettings.PERIOD_KEY, 4));
        assertMessageNames(ClaimBorderSettings.PERIOD_KEY, Map.of(ClaimBorderSettings.PERIOD_KEY, 101));
        assertMessageNames(ClaimBorderSettings.RADIUS_KEY, Map.of(ClaimBorderSettings.RADIUS_KEY, 7));
        // Edges further than ClaimOutline draws would never show.
        assertMessageNames(ClaimBorderSettings.RADIUS_KEY, Map.of(ClaimBorderSettings.RADIUS_KEY, ClaimOutline.VIEW_RADIUS + 1));
        assertMessageNames(ClaimBorderSettings.RADIUS_KEY, Map.of(ClaimBorderSettings.RADIUS_KEY, 10_000_000_000L));
    }

    @Test
    void nonWholeNumbersAreRefused() {
        assertMessageNames(ClaimBorderSettings.PERIOD_KEY, Map.of(ClaimBorderSettings.PERIOD_KEY, "10"));
        assertMessageNames(ClaimBorderSettings.RADIUS_KEY, Map.of(ClaimBorderSettings.RADIUS_KEY, 48.5));
    }

    private static void assertMessageNames(String key, Map<String, Object> config) {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> ClaimBorderSettings.parse(config::get));
        assertTrue(failure.getMessage().contains(key), failure.getMessage());
    }
}
