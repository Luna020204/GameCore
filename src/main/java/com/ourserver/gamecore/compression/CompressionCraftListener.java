package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemFactory;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.ItemStack;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Crafts condensed items in a 3x3 crafting table (GC-302).
 *
 * <ul>
 *   <li>Preview: when the grid matches {@link CondensedRecipe}, the result slot shows the
 *       condensed item instead of the vanilla result (a bone block for 9 bone meal). Any other
 *       grid keeps its vanilla result.</li>
 *   <li>Taking the result: the click is always cancelled, so vanilla never consumes the grid
 *       for a condensed result. Vanilla would take one item per slot, not 64.</li>
 * </ul>
 *
 * This does not clash with {@link CompressionItemGuard}: the guard clears the result only when
 * a condensed item is in the grid, and then this recipe never matches.
 */
final class CompressionCraftListener implements Listener {

    private final CondensedRecipe recipe;
    private final CustomItemIdentifier identifier;
    private final CustomItemFactory factory;

    CompressionCraftListener(CondensedRecipe recipe, CustomItemIdentifier identifier, CustomItemFactory factory) {
        this.recipe = Objects.requireNonNull(recipe, "recipe");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
        this.factory = Objects.requireNonNull(factory, "factory");
    }

    // After the guard (LOW), so the condensed result is the last word on a matching grid.
    @EventHandler(priority = EventPriority.HIGH)
    void onPrepareCraft(PrepareItemCraftEvent event) {
        CraftingInventory inventory = event.getInventory();
        if (recipe.match(slotsOf(inventory.getMatrix())).matched()) {
            inventory.setResult(factory.create(recipe.result()));
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    void onCraft(CraftItemEvent event) {
        ItemStack result = event.getInventory().getResult();
        if (result != null && !result.isEmpty() && isRecipeResult(identifier.identify(result))) {
            event.setCancelled(true);
        }
    }

    private List<MatrixSlot> slotsOf(ItemStack[] matrix) {
        List<MatrixSlot> slots = new ArrayList<>(matrix.length);
        for (ItemStack item : matrix) {
            if (item == null || item.isEmpty()) {
                slots.add(MatrixSlot.EMPTY);
            } else {
                slots.add(slotOf(item.getType(), item.getAmount(), identifier.identify(item)));
            }
        }
        return slots;
    }

    // The decisions below take no ItemStack, so they can be tested without a server.

    /** Anything GameCore can tell is custom, damaged or not, is not a raw item. */
    static MatrixSlot slotOf(Material material, int amount, CustomItemIdentification identification) {
        return new MatrixSlot(material, amount, !(identification instanceof CustomItemIdentification.NotCustom));
    }

    /** Only a valid item of this recipe's result; vanilla results are left to vanilla. */
    boolean isRecipeResult(CustomItemIdentification identification) {
        return identification instanceof CustomItemIdentification.Valid valid
                && valid.definition().equals(recipe.result());
    }
}
