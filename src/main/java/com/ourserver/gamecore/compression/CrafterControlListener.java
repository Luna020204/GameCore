package com.ourserver.gamecore.compression;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.IntSupplier;

/**
 * Crafter Control menu events. It only decides; {@link Actions} does the Paper work.
 *
 * <ul>
 *   <li>A plain right-click on a Crafter (HIGH, after claim protection at LOW) opens the menu instead
 *       of the Crafter. A click claim protection refused is left alone, so visitors of a claim get
 *       neither. Sneaking keeps vanilla.</li>
 *   <li>Every click and drag while the menu is the top inventory is cancelled, at LOWEST and again
 *       at HIGHEST: nothing can be taken from it or put in it, by any click type, number key, double
 *       click, shift click or drag, also from the player's own inventory below it.</li>
 *   <li>Breaking or blowing up the Crafter, or unloading its chunk, closes its menus.</li>
 * </ul>
 */
final class CrafterControlListener implements Listener {

    /** The Paper side of the menu. */
    interface Actions {
        void open(Player player, Block crafter);

        void toggle(Player player, CrafterControlMenu menu);

        void openCrafter(Player player, CrafterControlMenu menu);

        /** Closes every menu of this Crafter. */
        void closeAt(CrafterCraftQueue.Position crafter);

        /** Closes every menu of a Crafter in this chunk. */
        void closeInChunk(UUID world, int chunkX, int chunkZ);
    }

    private final CrafterMenus menus;
    private final Actions actions;
    private final IntSupplier currentTick;
    // Players whose menu opened this tick, for the off-hand half of the same click.
    private final Map<UUID, Integer> openedAt = new HashMap<>();

    CrafterControlListener(CrafterMenus menus, Actions actions, IntSupplier currentTick) {
        this.menus = Objects.requireNonNull(menus, "menus");
        this.actions = Objects.requireNonNull(actions, "actions");
        this.currentTick = Objects.requireNonNull(currentTick, "currentTick");
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onInteract(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        Player player = event.getPlayer();
        boolean mainHand = event.getHand() == EquipmentSlot.HAND;
        CrafterControl.Route route = CrafterControl.route(event.getAction() == Action.RIGHT_CLICK_BLOCK,
                block != null && block.getType() == Material.CRAFTER, player.isSneaking(), mainHand,
                event.useInteractedBlock() == Event.Result.DENY);
        if (route == CrafterControl.Route.VANILLA) {
            return;
        }
        if (route == CrafterControl.Route.SWALLOW) {
            Integer tick = openedAt.get(player.getUniqueId());
            if (tick == null || tick != currentTick.getAsInt()) {
                return; // the main hand did not open the menu: not ours
            }
        }
        // Vanilla would open the Crafter and use nothing else; the menu takes its place.
        event.setUseInteractedBlock(Event.Result.DENY);
        event.setUseItemInHand(Event.Result.DENY);
        if (route == CrafterControl.Route.MENU) {
            openedAt.put(player.getUniqueId(), currentTick.getAsInt());
            actions.open(player, block);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onClick(InventoryClickEvent event) {
        if (!(menuOf(event.getView().getTopInventory()) instanceof CrafterControlMenu menu)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        switch (CrafterControl.button(event.getRawSlot(), event.getClick())) {
            case TOGGLE -> actions.toggle(player, menu);
            case OPEN -> actions.openCrafter(player, menu);
            case NONE -> {
            }
        }
    }

    // Again last, in case another plugin uncancelled it.
    @EventHandler(priority = EventPriority.HIGHEST)
    void onClickLast(InventoryClickEvent event) {
        if (menuOf(event.getView().getTopInventory()) != null) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onDrag(InventoryDragEvent event) {
        if (menuOf(event.getView().getTopInventory()) != null) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onDragLast(InventoryDragEvent event) {
        onDrag(event);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onClose(InventoryCloseEvent event) {
        if (menuOf(event.getInventory()) instanceof CrafterControlMenu menu) {
            menus.closed(menu);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent event) {
        closeIfCrafter(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBlockExplode(BlockExplodeEvent event) {
        closeIfCrafters(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onEntityExplode(EntityExplodeEvent event) {
        closeIfCrafters(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onChunkUnload(ChunkUnloadEvent event) {
        actions.closeInChunk(event.getWorld().getUID(), event.getChunk().getX(), event.getChunk().getZ());
    }

    private void closeIfCrafters(List<Block> blocks) {
        for (Block block : blocks) {
            closeIfCrafter(block);
        }
    }

    private void closeIfCrafter(Block block) {
        if (block.getType() == Material.CRAFTER) {
            actions.closeAt(new CrafterCraftQueue.Position(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ()));
        }
    }

    static CrafterControlMenu menuOf(Inventory inventory) {
        return inventory != null && inventory.getHolder(false) instanceof CrafterControlMenu menu ? menu : null;
    }
}
