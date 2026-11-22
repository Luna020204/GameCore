package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemFactory;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Crafts condensed items in a 3x3 crafting table (GC-302).
 *
 * <ul>
 *   <li>Preview: when the grid matches {@link CondensedRecipe}, the result slot shows the
 *       condensed item instead of the vanilla result (a bone block for 9 bone meal). Any other
 *       grid keeps its vanilla result.</li>
 *   <li>Taking the result: the click is always cancelled, so vanilla never consumes the grid
 *       for a condensed result. Vanilla would take one item per slot, not 64. For a supported
 *       click the craft is then run on the next tick by {@link CondensedCraft}, after checking
 *       again that the player is online, still has the same crafting table open, and the grid
 *       still matches. Changing the inventory inside the cancelled click could leave the
 *       client showing something else, and the check catches a closed window or a second
 *       click in the meantime.</li>
 *   <li>Backup: whether every way of clicking the result slot fires a {@link CraftItemEvent}
 *       depends on the server (risk R4). So any click on a result slot showing the condensed
 *       item is also cancelled as a plain {@link InventoryClickEvent}: a number key, F, Q,
 *       Ctrl+Q, a middle click or a double click never takes it. Only the craft handler
 *       crafts; if a supported click ever came without a craft event, nothing is crafted.</li>
 * </ul>
 *
 * This does not clash with {@link CompressionItemGuard}: the guard clears the result only when
 * a condensed item is in the grid, and then this recipe never matches.
 */
final class CompressionCraftListener implements Listener {

    private final Plugin plugin;
    private final CondensedRecipe recipe;
    private final CustomItemIdentifier identifier;
    private final CustomItemFactory factory;

    CompressionCraftListener(Plugin plugin, CondensedRecipe recipe, CustomItemIdentifier identifier,
                             CustomItemFactory factory) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.recipe = Objects.requireNonNull(recipe, "recipe");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
        this.factory = Objects.requireNonNull(factory, "factory");
    }

    // After the guard (LOW), so the condensed result is the last word on a matching grid.
    @EventHandler(priority = EventPriority.HIGH)
    void onPrepareCraft(PrepareItemCraftEvent event) {
        CraftingInventory inventory = event.getInventory();
        if (matches(inventory)) {
            inventory.setResult(factory.create(recipe.result()));
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    void onCraft(CraftItemEvent event) {
        ItemStack result = event.getInventory().getResult();
        if (result == null || result.isEmpty() || !isRecipeResult(identifier.identify(result))) {
            return;
        }
        event.setCancelled(true);
        Target target = targetOf(event.getClick());
        if (target == null || event.getInventory().getType() != InventoryType.WORKBENCH) {
            return;
        }
        UUID playerId = event.getWhoClicked().getUniqueId();
        Inventory table = event.getInventory();
        plugin.getServer().getScheduler().runTask(plugin, () -> craftLater(playerId, table, target));
    }

    // Craft events are click events too; cancelling them here again changes nothing.
    @EventHandler(priority = EventPriority.LOW)
    void onClick(InventoryClickEvent event) {
        if (!(event.getClickedInventory() instanceof CraftingInventory inventory)) {
            return;
        }
        boolean resultSlot = event.getSlotType() == InventoryType.SlotType.RESULT;
        ItemStack result = resultSlot ? inventory.getResult() : null;
        boolean recipeResult = result != null && !result.isEmpty() && isRecipeResult(identifier.identify(result));
        if (cancelsClick(resultSlot, recipeResult)) {
            event.setCancelled(true);
        }
    }

    private void craftLater(UUID playerId, Inventory table, Target target) {
        Player player = plugin.getServer().getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return;
        }
        InventoryView view = player.getOpenInventory();
        if (!(view.getTopInventory() instanceof CraftingInventory inventory) || !inventory.equals(table)) {
            return; // closed, or another window: vanilla hands the grid back on close
        }
        ItemStack result = factory.create(recipe.result());
        CondensedCraft.Delivery delivery = target == Target.CURSOR
                ? cursorDelivery(view, result)
                : inventoryDelivery(player.getInventory(), result);
        if (CondensedCraft.run(recipe, grid(inventory), delivery) == CondensedCraft.Outcome.CRAFTED) {
            plugin.getServer().getPluginManager().callEvent(new CondensedCraftEvent(player, result));
        }
        // The grid is either empty now or unchanged; offer whatever it holds again.
        inventory.setResult(matches(inventory) ? factory.create(recipe.result()) : null);
        player.updateInventory();
    }

    private CondensedCraft.Grid<ItemStack[]> grid(CraftingInventory inventory) {
        return new CondensedCraft.Grid<>() {
            @Override
            public List<MatrixSlot> slots() {
                return slotsOf(inventory.getMatrix());
            }

            @Override
            public ItemStack[] snapshot() {
                ItemStack[] matrix = inventory.getMatrix();
                ItemStack[] copy = new ItemStack[matrix.length];
                for (int i = 0; i < matrix.length; i++) {
                    copy[i] = matrix[i] == null ? null : matrix[i].clone();
                }
                return copy;
            }

            @Override
            public void clear() {
                inventory.setMatrix(new ItemStack[inventory.getMatrix().length]);
            }

            @Override
            public void restore(ItemStack[] snapshot) {
                inventory.setMatrix(snapshot);
            }
        };
    }

    private static CondensedCraft.Delivery cursorDelivery(InventoryView view, ItemStack result) {
        return new CondensedCraft.Delivery() {
            @Override
            public boolean hasRoom() {
                ItemStack cursor = view.getCursor();
                boolean empty = cursor == null || cursor.isEmpty();
                return CondensedCraft.cursorHasRoom(empty, !empty && cursor.isSimilar(result),
                        empty ? 0 : cursor.getAmount(), result.getMaxStackSize());
            }

            @Override
            public boolean deliver() {
                if (!hasRoom()) {
                    return false;
                }
                ItemStack cursor = view.getCursor();
                if (cursor == null || cursor.isEmpty()) {
                    view.setCursor(result);
                } else {
                    cursor.setAmount(cursor.getAmount() + result.getAmount());
                    view.setCursor(cursor);
                }
                return true;
            }
        };
    }

    // Storage slots only (not armor or off hand), like a vanilla shift-click from the result slot.
    private static CondensedCraft.Delivery inventoryDelivery(PlayerInventory inventory, ItemStack result) {
        return new CondensedCraft.Delivery() {
            @Override
            public boolean hasRoom() {
                for (ItemStack item : inventory.getStorageContents()) {
                    if (item == null || item.isEmpty()
                            || (item.isSimilar(result) && item.getAmount() < item.getMaxStackSize())) {
                        return true;
                    }
                }
                return false;
            }

            @Override
            public boolean deliver() {
                // One item either fits whole or not at all, so a leftover means nothing was added.
                return inventory.addItem(result.clone()).isEmpty();
            }
        };
    }

    private boolean matches(CraftingInventory inventory) {
        return recipe.match(slotsOf(inventory.getMatrix())).matched();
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

    /** Where a click on the result slot sends the result, or null if it does not craft. */
    enum Target {
        CURSOR,
        INVENTORY
    }

    static Target targetOf(ClickType click) {
        return switch (click) {
            case LEFT, RIGHT -> Target.CURSOR;
            case SHIFT_LEFT, SHIFT_RIGHT -> Target.INVENTORY;
            default -> null;
        };
    }

    /** Every click on a result slot that shows this recipe's result is cancelled. */
    static boolean cancelsClick(boolean resultSlot, boolean recipeResult) {
        return resultSlot && recipeResult;
    }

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
