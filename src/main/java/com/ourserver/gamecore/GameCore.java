package com.ourserver.gamecore;

import com.ourserver.gamecore.common.item.CustomItemKeys;
import com.ourserver.gamecore.common.item.CustomItemProvider;
import com.ourserver.gamecore.common.item.CustomItemTestCommand;
import com.ourserver.gamecore.common.item.CustomItems;
import com.ourserver.gamecore.common.item.TestCustomItems;
import com.ourserver.gamecore.compression.CompressionItems;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.ArrayList;
import java.util.List;

public final class GameCore extends JavaPlugin {

    private CustomItems customItems;

    @Override
    public void onEnable() {
        saveDefaultConfig();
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
        getLogger().info("GameCore disabled");
    }

    /** The frozen custom item services. Only available while the plugin is enabled. */
    public CustomItems customItems() {
        if (customItems == null) {
            throw new IllegalStateException("GameCore is not enabled");
        }
        return customItems;
    }
}
