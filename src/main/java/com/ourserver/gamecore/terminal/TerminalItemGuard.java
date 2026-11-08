package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import org.bukkit.block.BlockState;
import org.bukkit.block.Crafter;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.ItemStack;
import java.util.Arrays;
import java.util.Objects;

/**
 * Stops terminal items from being used up the vanilla way. A Terminal Frame is an IRON_BARS
 * stack, so without this it would place as iron bars, and the placed block keeps no PDC.
 *
 * <ul>
 *   <li>Placing it is cancelled; it stays in the hand.</li>
 *   <li>Vanilla crafting, in a crafting table, the 2x2 grid or a crafter: no result while one is
 *       in the grid.</li>
 * </ul>
 *
 * The Auto-Sell Terminal recipe (GC-304) takes a frame as input and will need an exception here;
 * there is none yet. Dispensers and droppers only drop iron bars as an item, which is allowed.
 */
final class TerminalItemGuard implements Listener {

    private final CustomItemIdentifier identifier;

    TerminalItemGuard(CustomItemIdentifier identifier) {
        this.identifier = Objects.requireNonNull(identifier, "identifier");
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent event) {
        if (isTerminalItem(event.getItemInHand())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    void onPrepareCraft(PrepareItemCraftEvent event) {
        if (containsTerminalItem(event.getInventory().getMatrix())) {
            event.getInventory().setResult(null);
        }
    }

    // Second line of defence, in case a result was offered anyway.
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onCraft(CraftItemEvent event) {
        if (containsTerminalItem(event.getInventory().getMatrix())) {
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

    private boolean isTerminalItem(ItemStack item) {
        return item != null && !item.isEmpty() && TerminalItems.isTerminalItem(identifier.identify(item));
    }

    private boolean containsTerminalItem(ItemStack[] items) {
        return items != null && Arrays.stream(items).anyMatch(this::isTerminalItem);
    }
}
