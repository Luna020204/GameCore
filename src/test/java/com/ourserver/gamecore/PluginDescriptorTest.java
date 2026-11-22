package com.ourserver.gamecore;

import com.ourserver.gamecore.command.BalanceCommand;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks the processed plugin.yml, so a broken descriptor fails the build
 * instead of failing only when the server tries to load the plugin.
 */
class PluginDescriptorTest {

    private static YamlConfiguration descriptor;

    @BeforeAll
    static void loadDescriptor() throws Exception {
        try (InputStream in = PluginDescriptorTest.class.getClassLoader().getResourceAsStream("plugin.yml")) {
            assertNotNull(in, "plugin.yml is not on the classpath");
            try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                descriptor = YamlConfiguration.loadConfiguration(reader);
            }
        }
    }

    @Test
    void nameIsGameCore() {
        assertEquals("GameCore", descriptor.getString("name"));
    }

    @Test
    void versionIsFilledInByGradle() {
        String version = descriptor.getString("version");

        assertNotNull(version);
        assertFalse(version.isBlank());
        assertFalse(version.contains("${"), "version was not expanded: " + version);
    }

    @Test
    void mainClassIsAJavaPlugin() throws ClassNotFoundException {
        String main = descriptor.getString("main");
        assertNotNull(main);

        // initialize = false: JavaPlugin's constructor needs a running server.
        Class<?> mainClass = Class.forName(main, false, getClass().getClassLoader());

        assertEquals(GameCore.class, mainClass);
        assertTrue(JavaPlugin.class.isAssignableFrom(mainClass));
    }

    @Test
    void apiVersionIsSet() {
        assertNotNull(descriptor.getString("api-version"));
    }

    @Test
    void everyPlayerMayViewTheirOwnBalanceByDefault() {
        assertEquals("true", descriptor.getString("permissions." + BalanceCommand.PERMISSION + ".default"));
        assertNotNull(descriptor.getString("permissions." + BalanceCommand.PERMISSION + ".description"));
    }

    @Test
    void everyPlayerMayReadTheGuideByDefault() {
        assertEquals(true, descriptor.getBoolean("permissions.gamecore.guide.default"));
    }

    @Test
    void theAdminPermissionStaysOpOnly() {
        assertEquals("op", descriptor.getString("permissions.gamecore.admin.default"));
    }

    @Test
    void commandsAreRegisteredInCodeNotInTheDescriptor() {
        assertFalse(descriptor.contains("commands"));
    }
}
