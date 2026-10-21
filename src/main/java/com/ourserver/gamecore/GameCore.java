package com.ourserver.gamecore;

import org.bukkit.plugin.java.JavaPlugin;

public final class GameCore extends JavaPlugin {

    @Override
    public void onEnable() {
        // Feature modules register their listeners, commands and tasks here.
        getLogger().info("GameCore " + getPluginMeta().getVersion() + " enabled");
    }

    @Override
    public void onDisable() {
        getServer().getScheduler().cancelTasks(this);
        getLogger().info("GameCore disabled");
    }
}
