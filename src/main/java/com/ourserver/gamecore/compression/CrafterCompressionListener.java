package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.claims.ClaimIndex;
import com.ourserver.gamecore.common.item.CustomItemFactory;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Crafter;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Crafter Compression Mode on real Crafters (GC-301).
 *
 * <ul>
 *   <li>HIGH: a Crafter with the mode never crafts the vanilla way, so its craft is cancelled. Nothing
 *       else about the event is changed. When the grid is the full 576, it is noted for MONITOR.</li>
 *   <li>MONITOR: only reads. If the craft is still cancelled, the Crafter is queued for the next tick,
 *       at most once. A plugin that uncancelled it after HIGH gets the vanilla craft it asked for, and
 *       GameCore crafts nothing.</li>
 *   <li>Next tick: everything is checked again (chunk, block, mode, claim, marker, grid, output room)
 *       before {@link CrafterCompressionCraft} runs.</li>
 * </ul>
 *
 * {@link CompressionItemGuard} cancels at LOW when a condensed item is in the grid; this listener
 * ignores cancelled events at HIGH, so it never queues those, and such a grid never matches anyway.
 */
final class CrafterCompressionListener implements Listener {

    private final Plugin plugin;
    private final Logger logger;
    private final CrafterBlocks blocks;
    private final ClaimIndex claims;
    private final CondensedRecipe recipe;
    private final CustomItemIdentifier identifier;
    private final CustomItemFactory factory;
    private final CrafterCraftQueue queue = new CrafterCraftQueue();

    CrafterCompressionListener(Plugin plugin, CrafterBlocks blocks, ClaimIndex claims, CondensedRecipe recipe,
                               CustomItemIdentifier identifier, CustomItemFactory factory) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.logger = plugin.getLogger();
        this.blocks = Objects.requireNonNull(blocks, "blocks");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.recipe = Objects.requireNonNull(recipe, "recipe");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
        this.factory = Objects.requireNonNull(factory, "factory");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onCraft(CrafterCraftEvent event) {
        Block block = event.getBlock();
        if (!(block.getState(false) instanceof Crafter crafter)) {
            return;
        }
        if (queue.onHigh(position(block), decide(block, crafter))) {
            event.setCancelled(true);
        }
    }

    // Reads the event only. Not ignoreCancelled: the cancelled crafts are the ones it looks for.
    @EventHandler(priority = EventPriority.MONITOR)
    void onCraftMonitor(CrafterCraftEvent event) {
        CrafterCraftQueue.Position position = position(event.getBlock());
        if (queue.onMonitor(position, event.isCancelled())) {
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> craftLater(position));
            } catch (RuntimeException e) {
                queue.take(position); // disabling: the grid keeps its items
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onChunkUnload(ChunkUnloadEvent event) {
        Chunk chunk = event.getChunk();
        queue.dropChunk(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onChunkLoad(ChunkLoadEvent event) {
        reportPending(event.getChunk());
    }

    /** Reports Crafters in already loaded chunks that carry a pending marker, as on chunk load. */
    void reportLoaded() {
        for (World world : plugin.getServer().getWorlds()) {
            for (Chunk chunk : world.getLoadedChunks()) {
                reportPending(chunk);
            }
        }
    }

    void stop() {
        queue.clear();
    }

    private void reportPending(Chunk chunk) {
        for (BlockState state : chunk.getTileEntities(block -> block.getType() == Material.CRAFTER, false)) {
            if (state instanceof Crafter crafter) {
                blocks.pendingRecord(crafter.getPersistentDataContainer()).ifPresent(record -> logger.warning(
                        "Crafter at " + where(state.getBlock()) + " has an unconfirmed compression craft (" + record
                                + "). It does not compress and is not retried. An admin checks its output, then uses"
                                + " /crafter compress resolve <id> delivered|refund."));
            }
        }
    }

    private CrafterCompression.Decision decide(Block block, Crafter crafter) {
        PersistentDataContainer data = crafter.getPersistentDataContainer();
        boolean stored = blocks.modeStored(data);
        if (!stored) {
            return CrafterCompression.Decision.VANILLA;
        }
        Optional<UUID> here = claims.at(block.getWorld().getUID(), block.getX(), block.getZ(), System.currentTimeMillis())
                .map(active -> active.claim().claimId());
        return CrafterCompression.decide(true, CrafterCompression.claimApplies(blocks.boundClaim(data), here),
                blocks.pending(data),
                recipe.match(CrafterBlocks.slots(crafter.getInventory().getContents(), identifier)));
    }

    private void craftLater(CrafterCraftQueue.Position position) {
        if (!queue.take(position)) {
            return; // its chunk unloaded, or the plugin is stopping
        }
        World world = plugin.getServer().getWorld(position.world());
        if (world == null || !world.isChunkLoaded(position.x() >> 4, position.z() >> 4)) {
            return;
        }
        Block block = world.getBlockAt(position.x(), position.y(), position.z());
        if (!(block.getState(false) instanceof Crafter crafter)
                || decide(block, crafter) != CrafterCompression.Decision.COMPRESS) {
            return; // broken, mode off, claim gone, marker, or the grid changed: nothing is used up
        }
        CrafterBlocks.Target target = CrafterBlocks.target(block);
        ItemStack result = factory.create(recipe.result());
        CrafterCompressionCraft.Output output = switch (target) {
            case CrafterBlocks.Target.Store store -> CrafterBlocks.store(store.inventory(), result, this::isResult);
            case CrafterBlocks.Target.Drop drop -> CrafterBlocks.drop(drop.location(), result);
            case CrafterBlocks.Target.Blocked ignored -> null;
        };
        if (output == null) {
            return; // waits, like a full output
        }
        CrafterCompressionCraft.Result outcome =
                CrafterCompressionCraft.run(recipe, blocks.grid(block, identifier, recipe, target.describe()), output);
        report(block, target, outcome);
    }

    private boolean isResult(ItemStack item) {
        return identifier.identify(item) instanceof CustomItemIdentification.Valid valid
                && valid.definition().equals(recipe.result());
    }

    private void report(Block block, CrafterBlocks.Target target, CrafterCompressionCraft.Result outcome) {
        String where = where(block) + " -> " + target.describe();
        switch (outcome.outcome()) {
            case CRAFTED -> {
                if (outcome.failure() != null || outcome.markerLeft()) {
                    logger.log(Level.WARNING, "Crafter at " + where + " crafted Condensed Bone Meal, but not cleanly"
                            + (outcome.markerLeft() ? " (its pending marker stays: it waits for an admin)" : ""),
                            outcome.failure());
                }
            }
            case RESTORED -> logger.log(Level.WARNING, "Crafter at " + where
                    + ": Condensed Bone Meal did not arrive, so the 576 bone meal were put back", outcome.failure());
            case UNCONFIRMED -> logger.log(Level.SEVERE, "Crafter at " + where
                    + ": could not confirm whether Condensed Bone Meal arrived. Nothing was put back, so nothing"
                    + " was duplicated, and it is not retried. An admin checks the output, then uses"
                    + " /crafter compress resolve <id> delivered|refund (the ID is in /crafter compress status).",
                    outcome.failure());
            case NOT_STARTED -> {
                if (outcome.failure() != null) {
                    logger.log(Level.WARNING, "Crafter at " + where + ": compression craft did not start; nothing changed",
                            outcome.failure());
                }
            }
            case NOT_READY, OUTPUT_FULL -> {
                // Waits for the next pulse.
            }
        }
    }

    private static CrafterCraftQueue.Position position(Block block) {
        return new CrafterCraftQueue.Position(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }

    static String where(Block block) {
        return block.getWorld().getName() + " " + block.getX() + " " + block.getY() + " " + block.getZ();
    }
}
