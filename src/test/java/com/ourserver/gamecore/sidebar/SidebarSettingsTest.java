package com.ourserver.gamecore.sidebar;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** MS-108: the sidebar settings in config.yml. */
class SidebarSettingsTest {

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    @Test
    void missingKeysUseTheDefaults() {
        SidebarSettings settings = SidebarSettings.parse(key -> null);

        assertTrue(settings.enabled());
        assertEquals(Duration.ofSeconds(4), settings.refresh());
        assertEquals(80, settings.refreshTicks());
        assertEquals("SLABBYTE", plain(settings.title()));
        assertEquals("SURVIVAL SMP", plain(settings.footer()));
        assertTrue(settings.showBalance());
        assertTrue(settings.showClaims());
        assertFalse(settings.showClaimExpiry());
    }

    @Test
    void theShippedConfigHasTheDefaultsAndARefreshOfThreeToFiveSeconds() throws Exception {
        YamlConfiguration config;
        try (InputStream in = SidebarSettingsTest.class.getResourceAsStream("/config.yml")) {
            config = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }

        SidebarSettings shipped = SidebarSettings.parse(config::get);

        assertEquals(SidebarSettings.parse(key -> null), shipped);
        assertTrue(shipped.refresh().toSeconds() >= 3 && shipped.refresh().toSeconds() <= 5, shipped.refresh().toString());
    }

    @Test
    void everyKeyCanBeSet() {
        Map<String, Object> values = new HashMap<>();
        values.put(SidebarSettings.ENABLED_KEY, false);
        values.put(SidebarSettings.REFRESH_KEY, 5);
        values.put(SidebarSettings.TITLE_KEY, "<aqua>Other");
        values.put(SidebarSettings.FOOTER_KEY, "");
        values.put(SidebarSettings.SHOW_BALANCE_KEY, false);
        values.put(SidebarSettings.SHOW_CLAIMS_KEY, false);
        values.put(SidebarSettings.SHOW_CLAIM_EXPIRY_KEY, true);

        SidebarSettings settings = SidebarSettings.parse(values::get);

        assertFalse(settings.enabled());
        assertEquals(Duration.ofSeconds(5), settings.refresh());
        assertEquals("Other", plain(settings.title()));
        assertEquals("", plain(settings.footer()));
        assertFalse(settings.showBalance());
        assertFalse(settings.showClaims());
        assertTrue(settings.showClaimExpiry());
    }

    @Test
    void refreshOutsideOneToSixtySecondsIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> SidebarSettings.parse(key -> SidebarSettings.REFRESH_KEY.equals(key) ? 0 : null));
        assertThrows(IllegalArgumentException.class,
                () -> SidebarSettings.parse(key -> SidebarSettings.REFRESH_KEY.equals(key) ? 61 : null));
        assertEquals(Duration.ofSeconds(1),
                SidebarSettings.parse(key -> SidebarSettings.REFRESH_KEY.equals(key) ? 1 : null).refresh());
        assertEquals(Duration.ofSeconds(60),
                SidebarSettings.parse(key -> SidebarSettings.REFRESH_KEY.equals(key) ? 60 : null).refresh());
    }

    @Test
    void wrongTypesNameTheKey() {
        IllegalArgumentException refresh = assertThrows(IllegalArgumentException.class,
                () -> SidebarSettings.parse(key -> SidebarSettings.REFRESH_KEY.equals(key) ? "4" : null));
        assertTrue(refresh.getMessage().contains(SidebarSettings.REFRESH_KEY), refresh.getMessage());
        IllegalArgumentException enabled = assertThrows(IllegalArgumentException.class,
                () -> SidebarSettings.parse(key -> SidebarSettings.ENABLED_KEY.equals(key) ? "yes" : null));
        assertTrue(enabled.getMessage().contains(SidebarSettings.ENABLED_KEY), enabled.getMessage());
        IllegalArgumentException title = assertThrows(IllegalArgumentException.class,
                () -> SidebarSettings.parse(key -> SidebarSettings.TITLE_KEY.equals(key) ? 5 : null));
        assertTrue(title.getMessage().contains(SidebarSettings.TITLE_KEY), title.getMessage());
    }
}
