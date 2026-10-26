package com.ourserver.gamecore.database;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class DatabaseSettingsTest {

    @TempDir
    Path tempDir;

    private Path dataFolder() throws IOException {
        return Files.createDirectories(tempDir.resolve("plugins/GameCore"));
    }

    private DatabaseSettings parseFile(Object file) throws IOException {
        return DatabaseSettings.parse(dataFolder(), file, 30, 10);
    }

    @Test
    void shippedConfigDefaultsAreValid() throws Exception {
        YamlConfiguration config;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("config.yml")) {
            assertNotNull(in, "config.yml is not on the classpath");
            try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                config = YamlConfiguration.loadConfiguration(reader);
            }
        }

        DatabaseSettings settings = DatabaseSettings.parse(dataFolder(),
                config.get(DatabaseSettings.FILE_KEY),
                config.get(DatabaseSettings.STARTUP_TIMEOUT_KEY),
                config.get(DatabaseSettings.SHUTDOWN_TIMEOUT_KEY));

        assertEquals(dataFolder().resolve("gamecore.db").toAbsolutePath().normalize(), settings.file());
        assertEquals(Duration.ofSeconds(30), settings.startupTimeout());
        assertEquals(Duration.ofSeconds(10), settings.shutdownTimeout());
    }

    @Test
    void nestedRelativePathStaysInsideTheDataFolder() throws Exception {
        DatabaseSettings settings = parseFile("data/./gamecore.db");

        assertEquals(dataFolder().resolve("data/gamecore.db").toAbsolutePath().normalize(), settings.file());
    }

    // --- file path ---

    @Test
    void absolutePathIsRejected() throws Exception {
        String absolute = tempDir.resolve("elsewhere.db").toAbsolutePath().toString();

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> parseFile(absolute));
        assertTrue(e.getMessage().contains(DatabaseSettings.FILE_KEY));
    }

    @ParameterizedTest
    @ValueSource(strings = {"../gamecore.db", "data/../../gamecore.db", "..", ".", "", "   "})
    void pathsLeavingOrNotNamingAFileAreRejected(String file) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> parseFile(file));
        assertTrue(e.getMessage().contains(DatabaseSettings.FILE_KEY), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\\gamecore.db", "C:gamecore.db"})
    void windowsRootedPathsAreRejected(String file) {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"), "only rooted on Windows");

        assertThrows(IllegalArgumentException.class, () -> parseFile(file));
    }

    @Test
    void missingOrNonTextFileIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> parseFile(null));
        assertThrows(IllegalArgumentException.class, () -> parseFile(5));
    }

    // --- timeouts ---

    @Test
    void timeoutsWithinRangeAreAccepted() throws Exception {
        DatabaseSettings min = DatabaseSettings.parse(dataFolder(), "gamecore.db", 1, 1);
        DatabaseSettings max = DatabaseSettings.parse(dataFolder(), "gamecore.db",
                DatabaseSettings.MAX_STARTUP_TIMEOUT_SECONDS, DatabaseSettings.MAX_SHUTDOWN_TIMEOUT_SECONDS);

        assertEquals(Duration.ofSeconds(1), min.startupTimeout());
        assertEquals(Duration.ofSeconds(300), max.startupTimeout());
        assertEquals(Duration.ofSeconds(60), max.shutdownTimeout());
    }

    @Test
    void invalidStartupTimeoutsAreRejectedWithTheKeyName() throws Exception {
        Path folder = dataFolder();
        for (Object bad : new Object[] {0, -1, 301, 1.5, "30", true, null}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> DatabaseSettings.parse(folder, "gamecore.db", bad, 10), "accepted " + bad);
            assertTrue(e.getMessage().contains(DatabaseSettings.STARTUP_TIMEOUT_KEY), e.getMessage());
        }
    }

    @Test
    void invalidShutdownTimeoutsAreRejectedWithTheKeyName() throws Exception {
        Path folder = dataFolder();
        for (Object bad : new Object[] {0, -5, 61, 2.0, "10", null}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> DatabaseSettings.parse(folder, "gamecore.db", 30, bad), "accepted " + bad);
            assertTrue(e.getMessage().contains(DatabaseSettings.SHUTDOWN_TIMEOUT_KEY), e.getMessage());
        }
    }

    @Test
    void settingsRecordRejectsNonPositiveDurations() {
        Path file = tempDir.resolve("x.db");
        assertThrows(IllegalArgumentException.class, () -> new DatabaseSettings(file, Duration.ZERO, Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class,
                () -> new DatabaseSettings(file, Duration.ofSeconds(1), Duration.ofSeconds(-1)));
    }

    // --- symbolic links ---

    @Test
    void realPathCheckPassesForANormalFolder() throws Exception {
        DatabaseSettings settings = parseFile("data/gamecore.db");

        settings.checkRealPathInside(dataFolder());
    }

    @Test
    void folderLinkPointingOutsideIsRejected() throws Exception {
        Path outside = Files.createDirectories(tempDir.resolve("outside"));
        Path link = dataFolder().resolve("data");
        assumeTrue(trySymlink(link, outside), "this system does not allow creating symbolic links");
        DatabaseSettings settings = parseFile("data/gamecore.db");

        assertThrows(IllegalArgumentException.class, () -> settings.checkRealPathInside(dataFolder()));
    }

    @Test
    void fileLinkPointingOutsideIsRejected() throws Exception {
        Path outsideFile = Files.createFile(tempDir.resolve("outside.db"));
        Path link = dataFolder().resolve("gamecore.db");
        assumeTrue(trySymlink(link, outsideFile), "this system does not allow creating symbolic links");
        DatabaseSettings settings = parseFile("gamecore.db");

        assertThrows(IllegalArgumentException.class, () -> settings.checkRealPathInside(dataFolder()));
    }

    private static boolean trySymlink(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (IOException | UnsupportedOperationException e) {
            return false; // Windows needs Developer Mode or admin rights for this
        }
    }
}
