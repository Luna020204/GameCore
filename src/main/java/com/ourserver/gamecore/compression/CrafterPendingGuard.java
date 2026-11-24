package com.ourserver.gamecore.compression;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Crafter;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;

import java.util.List;
import java.util.Objects;

/**
 * Keeps a Crafter with an unconfirmed craft (see {@link CrafterCompressionCraft}) standing until an
 * admin has resolved it. Breaking it would throw away its marker, the only record of what to check
 * and refund. No player breaks it, admins included, and no explosion or mob (a wither) removes it;
 * after {@code /crafter compress resolve} it breaks normally. Crafters without a marker are not
 * touched. Cancelled first (LOW) so other plugins see it, and again last (HIGHEST).
 */
final class CrafterPendingGuard implements Listener {

    static final Component PROTECTED = Component.text(
            "This Crafter has an unconfirmed craft. An admin must resolve it before it can be broken.", NamedTextColor.RED);

    private final CrafterBlocks blocks;

    CrafterPendingGuard(CrafterBlocks blocks) {
        this.blocks = Objects.requireNonNull(blocks, "blocks");
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBreak(BlockBreakEvent event) {
        if (isProtected(event.getBlock())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(PROTECTED);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onBreakLast(BlockBreakEvent event) {
        if (!event.isCancelled() && isProtected(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onEntityExplode(EntityExplodeEvent event) {
        keepProtected(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onEntityExplodeLast(EntityExplodeEvent event) {
        keepProtected(event.blockList());
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBlockExplode(BlockExplodeEvent event) {
        keepProtected(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onBlockExplodeLast(BlockExplodeEvent event) {
        keepProtected(event.blockList());
    }

    // A wither or the dragon breaking blocks.
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (isProtected(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    /** Takes protected Crafters out of an explosion; everything else in it still breaks. */
    void keepProtected(List<Block> exploded) {
        exploded.removeIf(this::isProtected);
    }

    boolean isProtected(Block block) {
        return block.getType() == Material.CRAFTER && block.getState(false) instanceof Crafter crafter
                && blocks.pending(crafter.getPersistentDataContainer());
    }
}
