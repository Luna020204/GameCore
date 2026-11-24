package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.claims.ClaimIndex;
import com.ourserver.gamecore.command.SellableItems;
import com.ourserver.gamecore.common.item.CustomItems;
import com.ourserver.gamecore.economy.SellService;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.recipe.CraftingBookCategory;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import java.util.List;
import java.util.Objects;

/**
 * Wires terminals into the plugin. {@code GameCore#onEnable} creates it after the custom item
 * registry is frozen and calls {@link #enable()}; {@code onDisable} calls {@link #disable()}.
 * Listeners are unregistered by the server when the plugin is disabled, but recipes are not, so
 * the terminal recipes are removed here. Placed terminals keep their data in the barrel's PDC
 * ({@link TerminalBlocks}). Every 60 seconds {@link TerminalSellCycle} sells their stock through the
 * shared {@link SellService}; it is stopped in {@link #disable()}.
 */
public final class TerminalModule {

    private final com.ourserver.gamecore.admin.AutoSellSwitch autoSell;

    private final Plugin plugin;
    private final CustomItems items;
    private final NamespacedKey frameRecipeKey;
    private final NamespacedKey terminalRecipeKey;
    private final SellService sales;
    private final SellableItems sellable;
    private final ClaimIndex claims;
    private TerminalSellCycle sellCycle;
    private TerminalInspector inspector;
    private TerminalModels models;

    public TerminalModule(Plugin plugin, CustomItems items, SellService sales, SellableItems sellable, ClaimIndex claims,
                          com.ourserver.gamecore.admin.AutoSellSwitch autoSell) {
        this.autoSell = java.util.Objects.requireNonNull(autoSell, "autoSell");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.items = Objects.requireNonNull(items, "items");
        this.sales = Objects.requireNonNull(sales, "sales");
        this.sellable = Objects.requireNonNull(sellable, "sellable");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.frameRecipeKey = new NamespacedKey(plugin, TerminalFrameRecipe.KEY);
        this.terminalRecipeKey = new NamespacedKey(plugin, AutoSellTerminalRecipe.KEY);
    }

    public void enable() {
        Server server = plugin.getServer();
        PluginManager plugins = server.getPluginManager();
        plugins.registerEvents(new TerminalItemGuard(items.identifier()), plugin);
        plugins.registerEvents(new TerminalFrameCraftListener(frameRecipeKey, items.identifier()), plugin);
        plugins.registerEvents(new AutoSellTerminalCraftListener(terminalRecipeKey, items.identifier()), plugin);
        TerminalBlocks blocks = new TerminalBlocks(plugin);
        inspector = new TerminalInspector(server, blocks, claims);
        TerminalPlacementJournal journal = new TerminalPlacementJournal(plugin, blocks, items.factory());
        plugins.registerEvents(new TerminalBlockListener(plugin, blocks, claims, journal, items.identifier(), items.factory()), plugin);
        // Players already online (a plugin reload) do not join again; settle their records now.
        server.getOnlinePlayers().forEach(journal::recover);
        plugins.registerEvents(new TerminalProtectionListener(blocks), plugin);
        // The SlabByte Sell Terminal MK-I drawn over each terminal; the barrel and its data stay as they are.
        if (TerminalModel.enabled(plugin.getConfig()::get)) {
            models = new TerminalModels(plugin, blocks, new TerminalNeonStatus(server, blocks, claims, items.identifier(),
                    sellable, sales, autoSell));
            models.start();
        }
        sellCycle = new TerminalSellCycle(plugin, blocks, claims, items.identifier(), sellable, sales, autoSell);
        if (models != null) {
            sellCycle.onSold(models::sold);
        }
        sellCycle.start();
        // GDD 6.2: chunk state and AFK owners every 5 minutes. Its timer ends with every other task in onDisable.
        new TerminalCensus(plugin, blocks, claims, autoSell, plugin.getDataFolder().toPath()).start();
        TerminalCommand command = new TerminalCommand(plugin, blocks, claims);
        plugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> command.register(event.registrar()));

        for (Recipe recipe : List.of(frameRecipe(), terminalRecipe())) {
            NamespacedKey key = ((Keyed) recipe).getKey();
            // A recipe left over from an earlier enable would make addRecipe fail.
            server.removeRecipe(key);
            if (!server.addRecipe(recipe)) {
                throw new IllegalStateException("Could not add the recipe " + key);
            }
        }
    }

    /** Read-only terminal details for admins (GDD 6.2). Available after {@link #enable()}. */
    public TerminalInspector inspector() {
        if (inspector == null) {
            throw new IllegalStateException("TerminalModule is not enabled");
        }
        return inspector;
    }

    /** Stops the sell cycle and removes the recipes. Safe to call more than once. */
    public void disable() {
        if (models != null) {
            models.stop();
            models = null;
        }
        if (sellCycle != null) {
            sellCycle.stop();
        }
        Server server = plugin.getServer();
        server.removeRecipe(frameRecipeKey);
        server.removeRecipe(terminalRecipeKey);
    }

    /** Applies completed sales on the server thread once the database has finished shutting down. */
    public void finishShutdown() {
        if (sellCycle != null) {
            sellCycle.finishShutdown();
            sellCycle = null;
        }
    }

    private ShapedRecipe frameRecipe() {
        ShapedRecipe recipe = new ShapedRecipe(frameRecipeKey, items.factory().create(TerminalItems.TERMINAL_FRAME));
        recipe.shape(TerminalFrameRecipe.SHAPE.toArray(String[]::new));
        TerminalFrameRecipe.INGREDIENTS.forEach(recipe::setIngredient);
        recipe.setCategory(CraftingBookCategory.MISC);
        return recipe;
    }

    private ShapelessRecipe terminalRecipe() {
        ShapelessRecipe recipe = new ShapelessRecipe(terminalRecipeKey,
                items.factory().create(TerminalItems.AUTO_SELL_TERMINAL));
        AutoSellTerminalRecipe.INGREDIENTS.forEach(recipe::addIngredient);
        recipe.setCategory(CraftingBookCategory.MISC);
        return recipe;
    }
}
