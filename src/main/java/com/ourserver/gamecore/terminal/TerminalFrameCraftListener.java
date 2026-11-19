package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.block.Crafter;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import java.util.Arrays;
import java.util.Objects;

/**
 * Lets only vanilla items craft into a Terminal Frame (see {@link TerminalFrameRecipe}). The
 * recipe itself is a plain shaped recipe, so vanilla matches it by material; this refuses the
 * craft when the grid holds a GameCore custom item, in a crafting table and in a crafter.
 */
final class TerminalFrameCraftListener implements Listener {

    private final NamespacedKey recipeKey;
    private final CustomItemIdentifier identifier;

    TerminalFrameCraftListener(NamespacedKey recipeKey, CustomItemIdentifier identifier) {
        this.recipeKey = Objects.requireNonNull(recipeKey, "recipeKey");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
    }

    @EventHandler(priority = EventPriority.LOW)
    void onPrepareCraft(PrepareItemCraftEvent event) {
        if (isFrameRecipe(event.getRecipe()) && !acceptsGrid(event.getInventory().getMatrix())) {
            event.getInventory().setResult(null);
        }
    }

    // Second line of defence, in case a result was offered anyway.
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onCraft(CraftItemEvent event) {
        if (isFrameRecipe(event.getRecipe()) && !acceptsGrid(event.getInventory().getMatrix())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onCrafterCraft(CrafterCraftEvent event) {
        if (!isFrameRecipe(event.getRecipe())) {
            return;
        }
        BlockState state = event.getBlock().getState();
        if (state instanceof Crafter crafter && !acceptsGrid(crafter.getInventory().getContents())) {
            event.setCancelled(true);
        }
    }

    private boolean isFrameRecipe(Recipe recipe) {
        return recipe instanceof Keyed keyed && recipeKey.equals(keyed.getKey());
    }

    private boolean acceptsGrid(ItemStack[] items) {
        return items != null && TerminalFrameRecipe.acceptsIngredients(Arrays.stream(items)
                .filter(item -> item != null && !item.isEmpty())
                .map(identifier::identify));
    }
}
