package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import com.ourserver.gamecore.common.item.GameCoreRecipes;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.Crafter;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import java.util.Arrays;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Stops condensed items from being used up the vanilla way. A Condensed Bone Meal is a
 * BONE_MEAL stack standing for 576 raw items, so without this it would fertilize crops, fire
 * from dispensers and craft into bone blocks or white dye like one bone meal.
 *
 * <p>Only condensed items are guarded (see {@link CompressionRegistry#isCondensedItem}). Vanilla
 * items and other modules' custom items are left alone.
 *
 * <ul>
 *   <li>Using it from either hand: the item use is denied, the block interaction is not, so a
 *       player holding one can still open a chest.</li>
 *   <li>Dispensers do not fire it; it stays inside. Droppers only move items and are allowed.</li>
 *   <li>Vanilla crafting, in a crafting table or the 2x2 inventory grid: no result is offered,
 *       and taking one anyway is cancelled, except a condensed tool's grid (see {@link CondensedTools}). GameCore's own recipes are let through and check
 *       their ingredients themselves (see {@link GameCoreRecipes}).</li>
 *   <li>Crafters do not craft while one is in their grid.</li>
 * </ul>
 *
 * Crafters get no exception: a GameCore recipe that takes a condensed item is not crafted there.
 */
final class CompressionItemGuard implements Listener {

    private final CompressionRegistry registry;
    private final CustomItemIdentifier identifier;

    CompressionItemGuard(CompressionRegistry registry, CustomItemIdentifier identifier) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
    }

    @EventHandler(priority = EventPriority.LOW)
    void onInteract(PlayerInteractEvent event) {
        if (isCondensed(event.getItem())) {
            event.setUseItemInHand(Event.Result.DENY);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onDispense(BlockDispenseEvent event) {
        if (blocksDispense(event.getBlock().getType(), isCondensed(event.getItem()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    void onPrepareCraft(PrepareItemCraftEvent event) {
        if (!GameCoreRecipes.isGameCoreRecipe(event.getRecipe()) && containsCondensed(event.getInventory().getMatrix())
                && !makesCondensedTool(event.getInventory().getMatrix())) {
            event.getInventory().setResult(null);
        }
    }

    // Second line of defence, in case a result was offered anyway.
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onCraft(CraftItemEvent event) {
        if (!GameCoreRecipes.isGameCoreRecipe(event.getRecipe()) && containsCondensed(event.getInventory().getMatrix())
                && !makesCondensedTool(event.getInventory().getMatrix())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onCrafterCraft(CrafterCraftEvent event) {
        BlockState state = event.getBlock().getState();
        if (state instanceof Crafter crafter && containsCondensed(crafter.getInventory().getContents())) {
            event.setCancelled(true);
        }
    }

    // A condensed tool is crafted through the vanilla tool recipe of its shape (CondensedToolCraft).
    private boolean makesCondensedTool(ItemStack[] matrix) {
        return CondensedToolCraft.recipe(matrix, identifier).isPresent();
    }

    private boolean isCondensed(ItemStack item) {
        if (item == null || item.isEmpty()) {
            return false;
        }
        return registry.isCondensedItem(identifier.identify(item));
    }

    private boolean containsCondensed(ItemStack[] items) {
        return items != null && anyCondensed(Arrays.stream(items)
                .filter(item -> item != null && !item.isEmpty())
                .map(identifier::identify));
    }

    // The decisions below take no ItemStack, so they can be tested without a server.

    boolean anyCondensed(Stream<CustomItemIdentification> identifications) {
        return identifications.anyMatch(registry::isCondensedItem);
    }

    /** Only a dispenser uses up what it fires; a dropper just moves the item. */
    static boolean blocksDispense(Material blockType, boolean condensed) {
        return condensed && blockType == Material.DISPENSER;
    }
}
