package com.ourserver.gamecore.terminal;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import java.util.Objects;

/**
 * Keeps placed Auto-Sell Terminals from being destroyed or emptied other than by a player
 * (GC-305). Destroyed any other way, the barrel would drop as a plain barrel and the terminal
 * item, worth 576 bone meal, would be lost.
 *
 * <ul>
 *   <li>Explosions (entities and blocks such as beds) leave terminals standing. GC-307 decides
 *       raiding rules.</li>
 *   <li>Fire and entities that change blocks (withers, for example) do not remove them.</li>
 *   <li>Hoppers and hopper minecarts can put items in but not take them out: the 27 slots are
 *       input stock. Players take items out by opening it.</li>
 * </ul>
 *
 * Pistons cannot move barrels, so they need nothing here.
 */
final class TerminalProtectionListener implements Listener {

    private final TerminalBlocks blocks;

    TerminalProtectionListener(TerminalBlocks blocks) {
        this.blocks = Objects.requireNonNull(blocks, "blocks");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onBreak(org.bukkit.event.block.BlockBreakEvent event) {
        if (event.getBlock().getState(false) instanceof org.bukkit.block.Barrel barrel
                && barrel.getPersistentDataContainer().has(blocks.reservationKey)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onClick(org.bukkit.event.inventory.InventoryClickEvent event) {
        if (blocks.reserved(event.getView().getTopInventory())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if (blocks.reserved(event.getView().getTopInventory())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(blocks::isTerminal);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(blocks::isTerminal);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onBurn(BlockBurnEvent event) {
        if (blocks.isTerminal(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (blocks.isTerminal(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onMoveItem(InventoryMoveItemEvent event) {
        if (blocks.isTerminal(event.getSource()) || blocks.reserved(event.getDestination())) {
            event.setCancelled(true);
        }
    }
}
