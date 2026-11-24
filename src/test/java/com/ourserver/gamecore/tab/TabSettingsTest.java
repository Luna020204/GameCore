package com.ourserver.gamecore.tab;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TabSettingsTest {

    private static YamlConfiguration bundled() throws Exception {
        try (InputStream in = TabSettingsTest.class.getResourceAsStream("/config.yml")) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void missingKeysUseTheDefaults() {
        TabSettings settings = TabSettings.parse(key -> null);

        assertTrue(settings.enabled());
        assertEquals(80, settings.refreshIntervalTicks(), "about four seconds");
    }

    @Test
    void theShippedConfigMatchesTheDefaults() throws Exception {
        assertEquals(TabSettings.parse(key -> null), TabSettings.parse(bundled()::get));
    }

    @Test
    void anOldConfigWithoutTheSectionFallsBackToTheBundledDefaults() throws Exception {
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString("economy:\n  starting-balance-minor: 0\n");
        old.setDefaults(bundled());

        assertEquals(TabSettings.parse(key -> null), TabSettings.parse(old::get));
    }

    @Test
    void everyKeyCanBeSet() {
        TabSettings settings = TabSettings.parse(Map.<String, Object>of(
                TabSettings.ENABLED_KEY, false, TabSettings.INTERVAL_KEY, 20)::get);

        assertFalse(settings.enabled());
        assertEquals(20, settings.refreshIntervalTicks());
        assertEquals(1200, TabSettings.parse(Map.<String, Object>of(TabSettings.INTERVAL_KEY, 1200L)::get)
                .refreshIntervalTicks());
    }

    @Test
    void badValuesAreRefusedWithTheKeyInTheMessage() {
        for (Map<String, Object> bad : java.util.List.<Map<String, Object>>of(
                Map.of(TabSettings.ENABLED_KEY, "yes"),
                Map.of(TabSettings.INTERVAL_KEY, 19),
                Map.of(TabSettings.INTERVAL_KEY, 1201),
                Map.of(TabSettings.INTERVAL_KEY, 0),
                Map.of(TabSettings.INTERVAL_KEY, -80),
                Map.of(TabSettings.INTERVAL_KEY, 4.5),
                Map.of(TabSettings.INTERVAL_KEY, "80"))) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> TabSettings.parse(bad::get));
            assertTrue(e.getMessage().startsWith("tab."), e.getMessage());
        }
    }
}
