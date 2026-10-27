package com.ourserver.gamecore;

import com.ourserver.gamecore.database.DatabaseBootstrap;
import com.ourserver.gamecore.database.DatabaseException;
import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.DatabaseSettings;
import com.ourserver.gamecore.database.Migrations;
import com.ourserver.gamecore.identity.IdentitySettings;
import com.ourserver.gamecore.identity.PlayerAccountService;
import com.ourserver.gamecore.identity.PlayerLoginHandler;
import org.bukkit.configuration.Configuration;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * The services GameCore starts before its feature modules: the database and player accounts.
 *
 * @param database                the open, migrated database
 * @param databaseShutdownTimeout limit for closing the database on shutdown
 * @param accounts                player accounts
 * @param loginHandler            records logins and decides whether they may continue
 */
record GameCoreServices(DatabaseManager database, Duration databaseShutdownTimeout,
                        PlayerAccountService accounts, PlayerLoginHandler loginHandler) {

    /**
     * Reads every setting first, so a bad value stops startup before anything is opened. Then
     * opens and migrates the database (blocking, up to the startup timeout) and builds the
     * services on it. If building them fails, the database is closed again before the failure
     * is passed on.
     *
     * @throws IllegalArgumentException if a setting is invalid; nothing has been opened
     * @throws DatabaseException        if the database could not be opened or migrated; it is closed
     */
    static GameCoreServices start(Path dataFolder, Configuration config, Logger logger, Clock clock) {
        DatabaseSettings databaseSettings = DatabaseSettings.parse(dataFolder,
                config.get("database.file"),
                config.get("database.startup-timeout-seconds"),
                config.get("database.shutdown-timeout-seconds"));
        IdentitySettings identitySettings = IdentitySettings.parse(config.get(IdentitySettings.LOGIN_TIMEOUT_KEY));
        databaseSettings.checkRealPathInside(dataFolder);

        DatabaseManager database = DatabaseBootstrap.start(databaseSettings, logger, Migrations.all(), clock);
        Duration shutdownTimeout = databaseSettings.shutdownTimeout();
        return closeOnFailure(database, shutdownTimeout, logger, () -> {
            PlayerAccountService accounts = new PlayerAccountService(database, clock);
            PlayerLoginHandler loginHandler = new PlayerLoginHandler(accounts, identitySettings.loginTimeout(), logger);
            return new GameCoreServices(database, shutdownTimeout, accounts, loginHandler);
        });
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
}
