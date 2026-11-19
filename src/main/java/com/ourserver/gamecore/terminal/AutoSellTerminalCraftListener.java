package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Checks the ingredients of the Auto-Sell Terminal recipe (see {@link AutoSellTerminalRecipe}).
 * The item guards let GameCore recipes through, so this is the only check on this recipe.
 *
 * <ul>
 *   <li>Crafting table: no result unless the grid is one valid Terminal Frame and one valid
 *       Condensed Bone Meal; taking one anyway is cancelled.</li>
 *   <li>Crafters never craft it. Plain iron bars and bone meal would match the recipe there, and
 *       the guards already stop crafters holding the real items.</li>
 * </ul>
 */
final class AutoSellTerminalCraftListener implements Listener {

    private final NamespacedKey recipeKey;
    private final CustomItemIdentifier identifier;

    AutoSellTerminalCraftListener(NamespacedKey recipeKey, CustomItemIdentifier identifier) {
        this.recipeKey = Objects.requireNonNull(recipeKey, "recipeKey");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
    }

    @EventHandler(priority = EventPriority.LOW)
    void onPrepareCraft(PrepareItemCraftEvent event) {
        if (isTerminalRecipe(event.getRecipe()) && !acceptsGrid(event.getInventory().getMatrix())) {
            event.getInventory().setResult(null);
        }
    }

    // Second line of defence, in case a result was offered anyway.
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onCraft(CraftItemEvent event) {
        if (isTerminalRecipe(event.getRecipe()) && !acceptsGrid(event.getInventory().getMatrix())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onCrafterCraft(CrafterCraftEvent event) {
        if (isTerminalRecipe(event.getRecipe())) {
            event.setCancelled(true);
        }
    }

    private boolean isTerminalRecipe(Recipe recipe) {
        return recipe instanceof Keyed keyed && recipeKey.equals(keyed.getKey());
    }

    private boolean acceptsGrid(ItemStack[] items) {
        if (items == null) {
            return false;
        }
        List<CustomItemIdentification> slots = Arrays.stream(items)
                .filter(item -> item != null && !item.isEmpty())
                .map(identifier::identify)
                .toList();
        return AutoSellTerminalRecipe.acceptsIngredients(slots);
    }
}
