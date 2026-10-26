package com.ourserver.gamecore;

import com.ourserver.gamecore.common.item.CustomItemKeys;
import com.ourserver.gamecore.common.item.CustomItemProvider;
import com.ourserver.gamecore.common.item.CustomItemTestCommand;
import com.ourserver.gamecore.common.item.CustomItems;
import com.ourserver.gamecore.common.item.TestCustomItems;
import com.ourserver.gamecore.compression.CompressionItems;
import com.ourserver.gamecore.compression.CompressionModule;
import com.ourserver.gamecore.database.DatabaseBootstrap;
import com.ourserver.gamecore.database.DatabaseException;
import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.DatabaseSettings;
import com.ourserver.gamecore.database.Migrations;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

public final class GameCore extends JavaPlugin {

    private DatabaseManager database;
    private Duration databaseShutdownTimeout;
    private CustomItems customItems;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!startDatabase()) {
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        boolean itemTestCommands = TestCustomItems.isEnabled(getConfig());

        // Every module that owns custom items adds its provider here, before the
        // registry is frozen. Order matters only for getAll().
        List<CustomItemProvider> itemProviders = new ArrayList<>();
        itemProviders.add(CompressionItems::registerItems);
        if (itemTestCommands) {
            itemProviders.add(TestCustomItems::registerAll);
        }
        customItems = CustomItems.create(CustomItemKeys.forPlugin(this), itemProviders);

        // Feature modules register their listeners, commands and tasks here,
        // receiving customItems through their constructors.
        new CompressionModule(this, customItems).enable();
        if (itemTestCommands) {
            CustomItemTestCommand command = new CustomItemTestCommand(customItems);
            getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS,
                    event -> event.registrar().register(command.build(), CustomItemTestCommand.DESCRIPTION));
            getLogger().warning("Item test commands are enabled (" + TestCustomItems.CONFIG_PATH
                    + "). Development only: turn this off on production servers.");
        }

        getLogger().info("GameCore " + getPluginMeta().getVersion() + " enabled");
    }

    @Override
    public void onDisable() {
        getServer().getScheduler().cancelTasks(this);
        customItems = null;
        closeDatabase();
        getLogger().info("GameCore disabled");
    }

    /** The frozen custom item services. Only available while the plugin is enabled. */
    public CustomItems customItems() {
        if (customItems == null) {
            throw new IllegalStateException("GameCore is not enabled");
        }
        return customItems;
    }

    // Blocks the main thread until the database is open and migrated, or the startup timeout passes.
    private boolean startDatabase() {
        try {
            FileConfiguration config = getConfig();
            Path dataFolder = getDataFolder().toPath();
            DatabaseSettings settings = DatabaseSettings.parse(dataFolder,
                    config.get("database.file"),
                    config.get("database.startup-timeout-seconds"),
                    config.get("database.shutdown-timeout-seconds"));
            settings.checkRealPathInside(dataFolder);
            database = DatabaseBootstrap.start(settings, getLogger(), Migrations.all(), Clock.systemUTC());
            databaseShutdownTimeout = settings.shutdownTimeout();
            return true;
        } catch (IllegalArgumentException e) {
            getLogger().severe("Invalid database settings in config.yml: " + e.getMessage()
                    + ". GameCore will be disabled.");
            return false;
        } catch (DatabaseException e) {
            getLogger().log(Level.SEVERE, "GameCore could not start its database and will be disabled", e);
            return false;
        }
    }

    private void closeDatabase() {
        if (database == null) {
            return;
        }
        if (!database.close(databaseShutdownTimeout)) {
            getLogger().severe("The GameCore database could not be closed cleanly. SQLite recovers any"
                    + " unfinished transaction from its -wal file the next time the server starts; do not delete it.");
        }
        database = null;
    }
}
