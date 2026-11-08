package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.common.item.CustomItems;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.recipe.CraftingBookCategory;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import java.util.Objects;

/**
 * Wires terminals into the plugin. {@code GameCore#onEnable} creates it after the custom item
 * registry is frozen and calls {@link #enable()}; {@code onDisable} calls {@link #disable()}.
 * Listeners are unregistered by the server when the plugin is disabled, but recipes are not, so
 * the Terminal Frame recipe is removed here. Terminals do not use the database or permissions
 * yet.
 */
public final class TerminalModule {

    private final Plugin plugin;
    private final CustomItems items;
    private final NamespacedKey frameRecipeKey;

    public TerminalModule(Plugin plugin, CustomItems items) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.items = Objects.requireNonNull(items, "items");
        this.frameRecipeKey = new NamespacedKey(plugin, TerminalFrameRecipe.KEY);
    }

    public void enable() {
        Server server = plugin.getServer();
        PluginManager plugins = server.getPluginManager();
        plugins.registerEvents(new TerminalItemGuard(items.identifier()), plugin);
        plugins.registerEvents(new TerminalFrameCraftListener(frameRecipeKey, items.identifier()), plugin);

        // A recipe left over from an earlier enable would make addRecipe fail.
        server.removeRecipe(frameRecipeKey);
        if (!server.addRecipe(frameRecipe())) {
            throw new IllegalStateException("Could not add the Terminal Frame recipe " + frameRecipeKey);
        }
    }

    /** Removes the recipe. Safe to call more than once. */
    public void disable() {
        plugin.getServer().removeRecipe(frameRecipeKey);
    }

    private ShapedRecipe frameRecipe() {
        ShapedRecipe recipe = new ShapedRecipe(frameRecipeKey, items.factory().create(TerminalItems.TERMINAL_FRAME));
        recipe.shape(TerminalFrameRecipe.SHAPE.toArray(String[]::new));
        TerminalFrameRecipe.INGREDIENTS.forEach(recipe::setIngredient);
        recipe.setCategory(CraftingBookCategory.MISC);
        return recipe;
    }
}
