package com.ourserver.gamecore.welcome;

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

class WelcomeSettingsTest {

    private static YamlConfiguration bundled() throws Exception {
        try (InputStream in = WelcomeSettingsTest.class.getResourceAsStream("/config.yml")) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void missingKeysUseTheDefaults() {
        WelcomeSettings settings = WelcomeSettings.parse(key -> null);

        assertTrue(settings.enabled());
        assertEquals(8, settings.lineIntervalTicks());
        assertEquals("SlabByte", settings.serverName());
    }

    @Test
    void theShippedConfigMatchesTheDefaults() throws Exception {
        assertEquals(WelcomeSettings.parse(key -> null), WelcomeSettings.parse(bundled()::get));
    }

    @Test
    void anOldConfigWithoutTheSectionGetsTheWelcomeFromTheBundledDefaults() throws Exception {
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString("economy:\n  starting-balance-minor: 0\n");
        old.setDefaults(bundled());

        WelcomeSettings settings = WelcomeSettings.parse(old::get);

        assertTrue(settings.enabled());
        assertEquals("SlabByte", settings.serverName());
    }

    @Test
    void everyKeyCanBeSet() {
        Map<String, Object> values = Map.of(WelcomeSettings.ENABLED_KEY, false, WelcomeSettings.INTERVAL_KEY, 20,
                WelcomeSettings.SERVER_NAME_KEY, "");

        WelcomeSettings settings = WelcomeSettings.parse(values::get);

        assertFalse(settings.enabled());
        assertEquals(20, settings.lineIntervalTicks());
        assertEquals("", settings.serverName());
    }

    @Test
    void badValuesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> WelcomeSettings.parse(Map.<String, Object>of(
                WelcomeSettings.ENABLED_KEY, "yes")::get));
        assertThrows(IllegalArgumentException.class, () -> WelcomeSettings.parse(Map.<String, Object>of(
                WelcomeSettings.INTERVAL_KEY, 0)::get));
        assertThrows(IllegalArgumentException.class, () -> WelcomeSettings.parse(Map.<String, Object>of(
                WelcomeSettings.INTERVAL_KEY, 21)::get));
        assertThrows(IllegalArgumentException.class, () -> WelcomeSettings.parse(Map.<String, Object>of(
                WelcomeSettings.INTERVAL_KEY, 2.5)::get));
    }

    @Test
    void theWholeWelcomeTakesTwoToThreeSecondsByDefault() {
        long lines = WelcomeMessage.lines("SlabByte").size();
        long ticks = WelcomeChat.START_DELAY_TICKS + (lines - 1) * WelcomeSettings.parse(key -> null).lineIntervalTicks();

        assertTrue(ticks >= 40 && ticks <= 60, ticks + " ticks");
    }
}
