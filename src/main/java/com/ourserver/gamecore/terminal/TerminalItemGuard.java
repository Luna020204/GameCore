package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import com.ourserver.gamecore.common.item.GameCoreRecipes;
import org.bukkit.block.BlockState;
import org.bukkit.block.Crafter;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.FurnaceBurnEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.ItemStack;
import java.util.Arrays;
import java.util.Objects;

/**
 * Stops terminal items from being used up the vanilla way. A Terminal Frame is an IRON_BARS
 * stack and an Auto-Sell Terminal a BARREL stack, so without this they would place as plain
 * blocks, which keep no PDC, and the terminal would burn as furnace fuel.
 *
 * <ul>
 *   <li>Placing one is cancelled; it stays in the hand. The one exception is a valid Auto-Sell
 *       Terminal, which {@link TerminalBlockListener} turns into a working terminal (GC-305).
 *       Damaged copies ({@code Outdated} and the like) still cannot be placed.</li>
 *   <li>Vanilla crafting, in a crafting table, the 2x2 grid or a crafter: no result while one is
 *       in the grid. GameCore's own recipes are let through in crafting tables and check their
 *       ingredients themselves (see {@link GameCoreRecipes}); crafters get no exception.</li>
 *   <li>Furnace fuel: not burned.</li>
 * </ul>
 *
 * Dispensers and droppers only drop these as items, which is allowed.
 */
final class TerminalItemGuard implements Listener {

    private final CustomItemIdentifier identifier;

    TerminalItemGuard(CustomItemIdentifier identifier) {
        this.identifier = Objects.requireNonNull(identifier, "identifier");
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent event) {
        ItemStack item = event.getItemInHand();
        if (isTerminalItem(item) && !TerminalItems.isPlaceable(identifier.identify(item))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    void onPrepareCraft(PrepareItemCraftEvent event) {
        if (!GameCoreRecipes.isGameCoreRecipe(event.getRecipe()) && containsTerminalItem(event.getInventory().getMatrix())) {
            event.getInventory().setResult(null);
        }
    }

    // Second line of defence, in case a result was offered anyway.
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onCraft(CraftItemEvent event) {
        if (!GameCoreRecipes.isGameCoreRecipe(event.getRecipe()) && containsTerminalItem(event.getInventory().getMatrix())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onCrafterCraft(CrafterCraftEvent event) {
        BlockState state = event.getBlock().getState();
        if (state instanceof Crafter crafter && containsTerminalItem(crafter.getInventory().getContents())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBurn(FurnaceBurnEvent event) {
        if (isTerminalItem(event.getFuel())) {
            event.setCancelled(true);
        }
    }

    private boolean isTerminalItem(ItemStack item) {
        return item != null && !item.isEmpty() && TerminalItems.isTerminalItem(identifier.identify(item));
    }

    private boolean containsTerminalItem(ItemStack[] items) {
        return items != null && Arrays.stream(items).anyMatch(this::isTerminalItem);
    }
}
