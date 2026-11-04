package com.ourserver.gamecore;

import com.ourserver.gamecore.database.DatabaseException;
import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.DatabaseStartupException;
import com.ourserver.gamecore.economy.AuditReport;
import com.ourserver.gamecore.economy.EconomySettings;
import com.ourserver.gamecore.economy.LedgerAudit;
import com.ourserver.gamecore.economy.Money;
import net.kyori.adventure.text.Component;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
    private static final String STARTING_BALANCE = EconomySettings.STARTING_BALANCE_KEY;
    private static final UUID STEVE = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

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

    // --- economy settings ---

    @Test
    void bundledConfigStartsNewWalletsEmpty() throws Exception {
        assertEquals(0, bundledConfig().get(STARTING_BALANCE));
    }

    @Test
    void aConfigWithoutTheEconomyKeyStartsWalletsEmpty() throws Exception {
        // Nothing bundled behind it: the key really is missing.
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new java.io.StringReader(GC002_CONFIG));
        config.set("identity.login-timeout-seconds", 5);
        assertFalse(config.contains(STARTING_BALANCE));

        GameCoreServices services = GameCoreServices.start(dataFolder, config, LOGGER, Clock.systemUTC());
        try {
            assertTrue(login(services, STEVE).isEmpty());

            assertEquals(Money.ZERO, await(services.wallets().wallet(STEVE)).orElseThrow().balance());
            assertEquals(0, count(services, "SELECT count(*) FROM ledger_entries"));
        } finally {
            services.close(LOGGER);
        }
    }

    @Test
    void aZeroOrPositiveStartingBalanceStarts() throws Exception {
        for (Object value : new Object[] {0, 1, 10_000L, Money.MAX_MINOR}) {
            GameCoreServices services = startWithBalance(value);
            services.close(LOGGER);
        }
    }

    @Test
    void invalidEconomySettingStopsStartupBeforeTheDatabaseIsOpened() throws Exception {
        for (Object bad : new Object[] {"100", 1.5, true, -1, Money.MAX_MINOR + 1}) {
            YamlConfiguration config = defaultConfig();
            config.set(STARTING_BALANCE, bad);

            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> GameCoreServices.start(dataFolder, config, LOGGER, Clock.systemUTC()));

            assertTrue(e.getMessage().startsWith(STARTING_BALANCE), e.getMessage());
            assertFalse(Files.exists(dataFolder.resolve("gamecore.db")), "no database file may be created");
        }
    }

    // --- wallets at login ---

    @Test
    void startedServicesHaveWallets() throws Exception {
        GameCoreServices services = startWithBalance(0);
        try {
            assertTrue(services.wallets() != null);
            assertEquals(Optional.empty(), await(services.wallets().wallet(STEVE)));
        } finally {
            services.close(LOGGER);
        }
    }

    @Test
    void aFirstLoginWithAZeroStartingBalanceCreatesTheWalletWithoutAMint() throws Exception {
        GameCoreServices services = startWithBalance(0);
        try {
            assertEquals(Optional.empty(), login(services, STEVE));

            assertEquals(Money.ZERO, await(services.wallets().wallet(STEVE)).orElseThrow().balance());
            assertEquals("Steve", await(services.accounts().find(STEVE)).orElseThrow().lastKnownName());
            assertEquals(0, count(services, "SELECT count(*) FROM ledger_entries"));
            assertAuditPasses(services);
        } finally {
            services.close(LOGGER);
        }
    }

    @Test
    void aFirstLoginWithAPositiveStartingBalancePaysOneMint() throws Exception {
        GameCoreServices services = startWithBalance(10_000);
        try {
            assertEquals(Optional.empty(), login(services, STEVE));

            assertEquals(Money.ofMinor(10_000), await(services.wallets().wallet(STEVE)).orElseThrow().balance());
            assertEquals(1, count(services, "SELECT count(*) FROM ledger_entries WHERE transaction_id = 'sys:wallet-init:"
                    + STEVE + "' AND type = 'MINT' AND reason = 'wallet.initial' AND amount_minor = 10000"));
            assertEquals(1, count(services, "SELECT count(*) FROM ledger_entries"));
            assertAuditPasses(services);
        } finally {
            services.close(LOGGER);
        }
    }

    @Test
    void loggingInAgainPaysNothingMoreEvenAfterARestartWithAnotherStartingBalance() throws Exception {
        GameCoreServices services = startWithBalance(10_000);
        try {
            login(services, STEVE);
            login(services, STEVE);
            assertEquals(1, count(services, "SELECT count(*) FROM ledger_entries"));
        } finally {
            services.close(LOGGER);
        }

        GameCoreServices restarted = startWithBalance(99_999);
        try {
            assertEquals(Optional.empty(), login(restarted, STEVE));

            assertEquals(Money.ofMinor(10_000), await(restarted.wallets().wallet(STEVE)).orElseThrow().balance());
            assertEquals(1, count(restarted, "SELECT count(*) FROM ledger_entries"));
            assertEquals(1, count(restarted, "SELECT count(*) FROM wallets"));
            assertAuditPasses(restarted);
        } finally {
            restarted.close(LOGGER);
        }
    }

    @Test
    void aWalletThatCannotBeCreatedRefusesTheLoginAndStoresNoAccount() throws Exception {
        GameCoreServices services = startWithBalance(10_000);
        try {
            await(services.database().submit(c -> {
                try (PreparedStatement trigger = c.prepareStatement("CREATE TRIGGER wallets_fail BEFORE INSERT ON wallets"
                        + " BEGIN SELECT RAISE(ABORT, 'wallet insert fails (test)'); END")) {
                    trigger.execute();
                }
                return null;
            }));

            assertTrue(login(services, STEVE).isPresent());

            assertEquals(Optional.empty(), await(services.accounts().find(STEVE)));
            assertEquals(0, count(services, "SELECT count(*) FROM wallets"));
            assertEquals(0, count(services, "SELECT count(*) FROM ledger_entries"));
            assertFalse(services.database().isFailed());
        } finally {
            services.close(LOGGER);
        }
    }

    // --- startup ledger type check ---

    @Test
    void wrongLedgerTypesStopStartupAndCloseTheDatabase() throws Exception {
        startWithBalance(0).close(LOGGER);
        // A broken database, built in this test's temporary folder with a connection of its own.
        Path file = dataFolder.resolve("gamecore.db");
        try (Connection direct = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            execute(direct, "DROP TRIGGER ledger_entry_types_no_delete");
            execute(direct, "DELETE FROM ledger_entry_types WHERE type = 'TRANSFER'");
        }

        DatabaseStartupException e = assertThrows(DatabaseStartupException.class, () -> startWithBalance(0));

        assertInstanceOf(DatabaseException.class, e, "the type GameCore.startServices handles");
        assertInstanceOf(IllegalStateException.class, e.getCause());
        assertTrue(e.getCause().getMessage().contains("TRANSFER is missing"), e.getCause().getMessage());
        // SQLite removes these files when the last connection to the database closes.
        assertFalse(Files.exists(dataFolder.resolve("gamecore.db-wal")), "the database must be closed");
        assertFalse(Files.exists(dataFolder.resolve("gamecore.db-shm")), "the database must be closed");
    }

    @Test
    void aFinishedLedgerTypeCheckLetsStartupContinue() {
        GameCoreServices.awaitLedgerTypeCheck(CompletableFuture.completedFuture(null), Duration.ofSeconds(1));
    }

    @Test
    void aFailedLedgerTypeCheckBecomesAStartupFailure() {
        IllegalStateException boom = new IllegalStateException("types differ (test)");

        DatabaseStartupException e = assertThrows(DatabaseStartupException.class,
                () -> GameCoreServices.awaitLedgerTypeCheck(CompletableFuture.failedFuture(boom), Duration.ofSeconds(1)));

        assertSame(boom, e.getCause());
    }

    @Test
    void aLedgerTypeCheckThatDoesNotFinishBecomesAStartupFailure() {
        DatabaseStartupException e = assertThrows(DatabaseStartupException.class,
                () -> GameCoreServices.awaitLedgerTypeCheck(new CompletableFuture<>(), Duration.ofMillis(20)));

        assertInstanceOf(TimeoutException.class, e.getCause());
    }

    @Test
    void interruptionDuringTheLedgerTypeCheckIsKept() {
        Thread.currentThread().interrupt();
        try {
            DatabaseStartupException e = assertThrows(DatabaseStartupException.class,
                    () -> GameCoreServices.awaitLedgerTypeCheck(new CompletableFuture<>(), Duration.ofSeconds(30)));

            assertInstanceOf(InterruptedException.class, e.getCause());
        } finally {
            assertTrue(Thread.interrupted(), "the interrupt flag must be restored");
        }
    }

    // --- helpers ---

    private GameCoreServices startWithBalance(Object startingBalanceMinor) throws Exception {
        YamlConfiguration config = defaultConfig();
        config.set(STARTING_BALANCE, startingBalanceMinor);
        return GameCoreServices.start(dataFolder, config, LOGGER, Clock.systemUTC());
    }

    private static Optional<Component> login(GameCoreServices services, UUID id) {
        return services.loginHandler().admit(AsyncPlayerPreLoginEvent.Result.ALLOWED, id, "Steve");
    }

    private static int count(GameCoreServices services, String sql) throws Exception {
        return await(services.database().submit(c -> {
            try (PreparedStatement statement = c.prepareStatement(sql); ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }));
    }

    private static void assertAuditPasses(GameCoreServices services) throws Exception {
        AuditReport report = await(new LedgerAudit(services.database()).run());
        assertEquals(AuditReport.Result.PASS, report.result(), report.toString());
    }

    private static void execute(Connection connection, String sql) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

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
