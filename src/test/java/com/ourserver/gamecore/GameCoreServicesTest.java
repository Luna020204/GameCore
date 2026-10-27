package com.ourserver.gamecore;

import com.ourserver.gamecore.database.DatabaseManager;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameCoreServicesTest {

    private static final Logger LOGGER = Logger.getLogger(GameCoreServicesTest.class.getName());
    private static final long WAIT_SECONDS = 30;

    // config.yml as GC-002 wrote it on existing servers: no identity section.
    private static final String GC002_CONFIG = """
            debug:
              item-test-commands: false
            database:
              file: gamecore.db
              startup-timeout-seconds: 30
              shutdown-timeout-seconds: 10
            """;

    @TempDir
    Path dataFolder;

    @Test
    void existingConfigWithoutTheIdentityKeyUsesTheBundledDefault() throws Exception {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new java.io.StringReader(GC002_CONFIG));
        assertFalse(config.isSet("identity.login-timeout-seconds"));
        config.setDefaults(bundledConfig()); // what JavaPlugin.getConfig() does with the jar's config.yml

        GameCoreServices services = GameCoreServices.start(dataFolder, config, LOGGER, Clock.systemUTC());
        try {
            assertEquals(5, config.get("identity.login-timeout-seconds"));
            assertEquals(Duration.ofSeconds(10), services.databaseShutdownTimeout());
            assertEquals("players", await(services.database().submit(c -> {
                try (PreparedStatement statement = c.prepareStatement(
                        "SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'players'");
                     ResultSet result = statement.executeQuery()) {
                    return result.next() ? result.getString(1) : null;
                }
            })));
            UUID id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
            assertTrue(await(services.accounts().recordLogin(id, "Steve")).newAccount());
        } finally {
            services.close(LOGGER);
        }
        assertDatabaseClosed(services.database());
    }

    @Test
    void bundledConfigHasTheDocumentedDefault() throws Exception {
        assertEquals(5, bundledConfig().get("identity.login-timeout-seconds"));
    }

    @Test
    void invalidIdentitySettingStopsStartupBeforeTheDatabaseIsOpened() throws Exception {
        for (Object bad : new Object[] {0, 31, "5", 2.5}) {
            YamlConfiguration config = YamlConfiguration.loadConfiguration(new java.io.StringReader(GC002_CONFIG));
            config.setDefaults(bundledConfig());
            config.set("identity.login-timeout-seconds", bad);

            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> GameCoreServices.start(dataFolder, config, LOGGER, Clock.systemUTC()));

            assertTrue(e.getMessage().startsWith("identity.login-timeout-seconds"), e.getMessage());
            assertFalse(Files.exists(dataFolder.resolve("gamecore.db")), "no database file may be created");
        }
    }

    @Test
    void invalidDatabaseSettingStopsStartupBeforeTheDatabaseIsOpened() throws Exception {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new java.io.StringReader(GC002_CONFIG));
        config.setDefaults(bundledConfig());
        config.set("database.shutdown-timeout-seconds", 0);

        assertThrows(IllegalArgumentException.class,
                () -> GameCoreServices.start(dataFolder, config, LOGGER, Clock.systemUTC()));
        assertFalse(Files.exists(dataFolder.resolve("gamecore.db")));
    }

    @Test
    void failingModuleStartupClosesTheDatabaseAndRefusesLogins() throws Exception {
        GameCoreServices services = GameCoreServices.start(dataFolder, defaultConfig(), LOGGER, Clock.systemUTC());
        IllegalStateException boom = new IllegalStateException("custom item registry failed");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> services.startModulesOrClose(LOGGER, () -> {
                    throw boom;
                }));

        assertSame(boom, thrown);
        assertDatabaseClosed(services.database());
        UUID id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        assertInstanceOf(IllegalStateException.class, assertThrows(ExecutionException.class,
                () -> services.accounts().recordLogin(id, "Steve").get(WAIT_SECONDS, TimeUnit.SECONDS)).getCause());
        assertTrue(services.loginHandler()
                .admit(org.bukkit.event.player.AsyncPlayerPreLoginEvent.Result.ALLOWED, id, "Steve").isPresent());
        // Closing again later, as onDisable would, is harmless.
        services.close(LOGGER);
    }

    @Test
    void errorDuringModuleStartupAlsoClosesTheDatabase() throws Exception {
        GameCoreServices services = GameCoreServices.start(dataFolder, defaultConfig(), LOGGER, Clock.systemUTC());

        assertThrows(NoClassDefFoundError.class, () -> services.startModulesOrClose(LOGGER, () -> {
            throw new NoClassDefFoundError("simulated");
        }));

        assertDatabaseClosed(services.database());
    }

    @Test
    void successfulModuleStartupLeavesEverythingOpen() throws Exception {
        GameCoreServices services = GameCoreServices.start(dataFolder, defaultConfig(), LOGGER, Clock.systemUTC());
        try {
            AtomicBoolean ran = new AtomicBoolean();
            services.startModulesOrClose(LOGGER, () -> ran.set(true));

            assertTrue(ran.get());
            UUID id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
            assertTrue(await(services.accounts().recordLogin(id, "Steve")).newAccount());
        } finally {
            services.close(LOGGER);
        }
    }

    @Test
    void failureAfterTheDatabaseStartedClosesTheDatabase() throws Exception {
        DatabaseManager database = new DatabaseManager(dataFolder.resolve("gamecore.db"), LOGGER);
        await(database.open());
        IllegalStateException boom = new IllegalStateException("service setup failed");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> GameCoreServices.closeOnFailure(database, Duration.ofSeconds(5), LOGGER, () -> {
                    throw boom;
                }));

        assertSame(boom, thrown);
        assertDatabaseClosed(database);
    }

    @Test
    void errorAfterTheDatabaseStartedAlsoClosesTheDatabase() throws Exception {
        DatabaseManager database = new DatabaseManager(dataFolder.resolve("gamecore.db"), LOGGER);
        await(database.open());

        assertThrows(StackOverflowError.class,
                () -> GameCoreServices.closeOnFailure(database, Duration.ofSeconds(5), LOGGER, () -> {
                    throw new StackOverflowError("simulated");
                }));

        assertDatabaseClosed(database);
    }

    @Test
    void successfulSetupLeavesTheDatabaseOpen() throws Exception {
        DatabaseManager database = new DatabaseManager(dataFolder.resolve("gamecore.db"), LOGGER);
        await(database.open());
        try {
            String value = GameCoreServices.closeOnFailure(database, Duration.ofSeconds(5), LOGGER, () -> "ready");

            assertEquals("ready", value);
            assertEquals(1, (int) await(database.submit(c -> 1)));
        } finally {
            database.close();
        }
    }

    // --- helpers ---

    private static YamlConfiguration defaultConfig() throws Exception {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new java.io.StringReader(GC002_CONFIG));
        config.setDefaults(bundledConfig());
        return config;
    }

    private static YamlConfiguration bundledConfig() throws Exception {
        try (InputStream in = GameCoreServicesTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            assertTrue(in != null, "config.yml must be on the classpath");
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    private static void assertDatabaseClosed(DatabaseManager database) {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> database.submit(c -> 1).get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, e.getCause());
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }
}
