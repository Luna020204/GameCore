package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItems;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import java.util.Objects;

/**
 * Wires compression into the plugin. {@code GameCore#onEnable} creates it after the custom item
 * registry is frozen and calls {@link #enable()}; listeners are unregistered by the server when
 * the plugin is disabled. Compression does not use the database or permissions.
 */
public final class CompressionModule {

    private final Plugin plugin;
    private final CustomItems items;

    public CompressionModule(Plugin plugin, CustomItems items) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.items = Objects.requireNonNull(items, "items");
    }

    public void enable() {
        CompressionRegistry registry = CompressionRegistry.ofEnabled();
        PluginManager plugins = plugin.getServer().getPluginManager();
        plugins.registerEvents(new CompressionItemGuard(registry, items.identifier()), plugin);
        plugins.registerEvents(new CondensedToolCraft(plugin, items.identifier(), items.factory()), plugin);
        for (CondensedRecipe recipe : CondensedRecipe.all()) {
            plugins.registerEvents(new CompressionCraftListener(plugin, recipe, items.identifier(), items.factory()), plugin);
        }
    }
}
