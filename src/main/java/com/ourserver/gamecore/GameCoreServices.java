package com.ourserver.gamecore;

import com.ourserver.gamecore.admin.AdminAudit;
import com.ourserver.gamecore.admin.AutoSellSwitch;
import com.ourserver.gamecore.claims.ClaimService;
import com.ourserver.gamecore.database.DatabaseBootstrap;
import com.ourserver.gamecore.database.DatabaseException;
import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.DatabaseSettings;
import com.ourserver.gamecore.database.DatabaseStartupException;
import com.ourserver.gamecore.database.Migrations;
import com.ourserver.gamecore.economy.EconomyServices;
import com.ourserver.gamecore.economy.EconomySettings;
import com.ourserver.gamecore.economy.MarketBoard;
import com.ourserver.gamecore.economy.MarketPriceHistory;
import com.ourserver.gamecore.economy.MarketSettings;
import com.ourserver.gamecore.market.BlockPrices;
import com.ourserver.gamecore.quarry.QuarrySettings;
import com.ourserver.gamecore.economy.MarketSupply;
import com.ourserver.gamecore.economy.SellService;
import com.ourserver.gamecore.economy.WalletService;
import com.ourserver.gamecore.identity.IdentitySettings;
import com.ourserver.gamecore.identity.PlayerAccountService;
import com.ourserver.gamecore.identity.PlayerLoginHandler;
import org.bukkit.configuration.Configuration;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * The services GameCore starts before its feature modules: the database, player accounts and wallets.
 *
 * @param database                the open, migrated database
 * @param databaseShutdownTimeout limit for closing the database on shutdown
 * @param accounts                player accounts; recording a login also makes sure of the wallet
 * @param loginHandler            records logins and decides whether they may continue
 * @param wallets                 wallet balances and transactions
 * @param sales                   server purchases: /sell and the auto-sell terminals
 * @param marketBoard             public buy prices for /market
 * @param claims                  land claims
 * @param adminAudit              the admin event log (GDD 6.2)
 * @param autoSell                the emergency auto-sell stop, loaded from the admin event log
 * @param marketSupply            the 24-hour supply V per resource, for admin inspection
 * @param marketSettings          the configured price curves, for admin inspection
 * @param priceHistory            price samples per resource (GDD 7.2)
 * @param blockPrices             what the server pays for every placeable block
 */
record GameCoreServices(DatabaseManager database, Duration databaseShutdownTimeout,
                        PlayerAccountService accounts, PlayerLoginHandler loginHandler, WalletService wallets,
                        SellService sales, MarketBoard marketBoard, ClaimService claims,
                        AdminAudit adminAudit, AutoSellSwitch autoSell, MarketSupply marketSupply,
                        MarketSettings marketSettings, MarketPriceHistory priceHistory, BlockPrices blockPrices) {

    /**
     * Reads every setting first, so a bad value stops startup before anything is opened. Then
     * opens and migrates the database (blocking, up to the startup timeout), checks the ledger
     * entry types (blocking, up to the startup timeout again) and builds the services on it. If
     * any of that fails, the database is closed again before the failure is passed on.
     *
     * @throws IllegalArgumentException if a setting is invalid; nothing has been opened
     * @throws DatabaseException        if the database could not be opened, migrated or checked; it is closed
     */
    static GameCoreServices start(Path dataFolder, Configuration config, Logger logger, Clock clock) {
        DatabaseSettings databaseSettings = DatabaseSettings.parse(dataFolder,
                config.get("database.file"),
                config.get("database.startup-timeout-seconds"),
                config.get("database.shutdown-timeout-seconds"));
        IdentitySettings identitySettings = IdentitySettings.parse(config.get(IdentitySettings.LOGIN_TIMEOUT_KEY));
        EconomySettings economySettings = EconomySettings.parse(config.get(EconomySettings.STARTING_BALANCE_KEY));
        BlockPrices blockPrices = blockPrices(config, logger);
        MarketSettings marketSettings = MarketSettings.parse(config::get).with(blockPrices.curves())
                .with(QuarrySettings.parse(config::get).curves());
        databaseSettings.checkRealPathInside(dataFolder);

        DatabaseManager database = DatabaseBootstrap.start(databaseSettings, logger, Migrations.all(), clock);
        Duration shutdownTimeout = databaseSettings.shutdownTimeout();
        return closeOnFailure(database, shutdownTimeout, logger, () -> {
            EconomyServices economy = EconomyServices.create(database, economySettings, marketSettings, clock, logger);
            awaitLedgerTypeCheck(economy.verifyLedgerTypes(), databaseSettings.startupTimeout());
            PlayerAccountService accounts = new PlayerAccountService(database, clock, List.of(economy.loginParticipant()));
            PlayerLoginHandler loginHandler = new PlayerLoginHandler(accounts, identitySettings.loginTimeout(), logger);
            ClaimService claims = new ClaimService(database, clock, economy.wallets());
            awaitClaimIndex(claims.loadIndex(), databaseSettings.startupTimeout());
            logger.info("Loaded " + claims.index().size() + " active claim(s) for protection");
            logger.info("The market buys " + blockPrices.size() + " kinds of block as well as iron, gold and bone meal");
            AdminAudit adminAudit = new AdminAudit(database, clock);
            AutoSellSwitch autoSell = new AutoSellSwitch(awaitAutoSellState(adminAudit.autoSellStopped(),
                    databaseSettings.startupTimeout()));
            if (autoSell.stopped()) {
                logger.warning("Auto-Sell Terminals are stopped by an admin (/gcadmin autosell resume to restart them)");
            }
            return new GameCoreServices(database, shutdownTimeout, accounts, loginHandler, economy.wallets(),
                    economy.sales(), economy.marketBoard(), claims, adminAudit, autoSell, economy.marketSupply(),
                    marketSettings, economy.priceHistory(), blockPrices);
        });
    }

    /**
     * Waits for the startup ledger type check, on the calling thread, before any player can join.
     *
     * @throws DatabaseStartupException if the check failed, or did not finish within {@code timeout}
     */
    /**
     * Waits for the active claims to load into memory before any player can join, so protection
     * never runs on an empty index (GC-103).
     *
     * @throws DatabaseStartupException if loading failed, or did not finish within {@code timeout}
     */
    static void awaitClaimIndex(CompletableFuture<Void> load, Duration timeout) {
        try {
            load.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new DatabaseStartupException("Loading the claims did not finish within " + timeout, e);
        } catch (ExecutionException e) {
            throw new DatabaseStartupException("Loading the claims failed", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DatabaseStartupException("Interrupted while loading the claims", e);
        }
    }

    /**
     * Reads the emergency auto-sell stop before terminals can sell, so a stop survives a restart.
     *
     * @throws DatabaseStartupException if reading failed, or did not finish within {@code timeout}
     */
    static boolean awaitAutoSellState(CompletableFuture<Boolean> read, Duration timeout) {
        try {
            return read.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new DatabaseStartupException("Reading the auto-sell stop did not finish within " + timeout, e);
        } catch (ExecutionException e) {
            throw new DatabaseStartupException("Reading the auto-sell stop failed", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DatabaseStartupException("Interrupted while reading the auto-sell stop", e);
        }
    }

    static void awaitLedgerTypeCheck(CompletableFuture<Void> check, Duration timeout) {
        try {
            check.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new DatabaseStartupException("The ledger entry type check did not finish within " + timeout, e);
        } catch (ExecutionException e) {
            throw new DatabaseStartupException("The ledger entry type check failed", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DatabaseStartupException("Interrupted during the ledger entry type check", e);
        }
    }

    /** Runs {@code init}; if it throws, closes {@code database} and passes the failure on. */
    static <T> T closeOnFailure(DatabaseManager database, Duration shutdownTimeout, Logger logger, Supplier<T> init) {
        try {
            return init.get();
        } catch (RuntimeException | Error e) {
            try {
                closeDatabase(database, shutdownTimeout, logger);
            } catch (RuntimeException | Error closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
    }

    /** Closes the database within {@code shutdownTimeout}, logging if that cannot be confirmed. */
    static void closeDatabase(DatabaseManager database, Duration shutdownTimeout, Logger logger) {
        Objects.requireNonNull(database, "database");
        if (!database.close(shutdownTimeout)) {
            logger.severe("The GameCore database could not be closed cleanly. SQLite recovers any"
                    + " unfinished transaction from its -wal file the next time the server starts; do not delete it.");
        }
    }

    /**
     * Runs the rest of plugin startup on these services. If it throws, the database is closed
     * before the failure is passed on, so startup never leaves it open behind a failed plugin,
     * whether or not the server calls {@code onDisable} afterwards.
     */
    void startModulesOrClose(Logger logger, Runnable modules) {
        closeOnFailure(database, databaseShutdownTimeout, logger, () -> {
            modules.run();
            return null;
        });
    }

    void close(Logger logger) {
        closeDatabase(database, databaseShutdownTimeout, logger);
    }

    private static BlockPrices blockPrices(Configuration config, Logger logger) {
        try {
            return BlockPrices.from(config::get);
        } catch (LinkageError | IllegalStateException e) {
            // Without a running server (tests, tools) nothing says which items are blocks.
            logger.warning("Blocks are not bought: the server's block list could not be read (" + e + ")");
            return BlockPrices.NONE;
        }
    }
}
