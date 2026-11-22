package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.common.item.CustomItemFactory;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Placing and breaking Auto-Sell Terminals (GC-305).
 *
 * <ul>
 *   <li>Placing a valid Auto-Sell Terminal item leaves a barrel marked with
 *       {@link TerminalBlockData}; the placer is owner and recipient. {@link TerminalItemGuard}
 *       cancels every other terminal item placement first. The mark is written during the event
 *       and checked again on the next tick, in case the server wrote the block entity again after
 *       the event.</li>
 *   <li>Breaking a terminal drops one new Auto-Sell Terminal item (none in creative, as with any
 *       block) and all of its stock. The registration goes with the block. The stock is taken out
 *       of the barrel and dropped here, so the vanilla drops (a plain barrel and the stock) are
 *       switched off and nothing drops twice.</li>
 *   <li>Crash safety (GC-308, MS-85): a placement is recorded in the player's PDC and saved with
 *       the player before the world is saved, then cleared; a record left by a crash is settled
 *       when the player next joins ({@link TerminalPlacementJournal}). A break saves the world on
 *       the next tick, so the removed barrel and its drops reach the disk together.</li>
 * </ul>
 *
 * Both run at MONITOR, after any other plugin could still cancel the event.
 */
final class TerminalBlockListener implements Listener {

    private final Plugin plugin;
    private final TerminalBlocks blocks;
    private final CustomItemIdentifier identifier;
    private final CustomItemFactory factory;
    private final Logger logger;

    private final com.ourserver.gamecore.claims.ClaimIndex claims;
    private final TerminalPlacementJournal journal;

    TerminalBlockListener(Plugin plugin, TerminalBlocks blocks, com.ourserver.gamecore.claims.ClaimIndex claims,
                          TerminalPlacementJournal journal, CustomItemIdentifier identifier,
                          CustomItemFactory factory) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
        this.journal = Objects.requireNonNull(journal, "journal");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
        this.factory = Objects.requireNonNull(factory, "factory");
        this.logger = plugin.getLogger();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent event) {
        ItemStack item = event.getItemInHand();
        if (item == null || item.isEmpty() || !TerminalItems.isPlaceable(identifier.identify(item))) {
            return;
        }
        Block block = event.getBlockPlaced();
        long now = System.currentTimeMillis();
        TerminalBlockData data = TerminalBlockData.placedBy(event.getPlayer().getUniqueId(), now);
        // GDD 4.4: a terminal belongs to the claim it is placed in, and stops when that claim expires.
        TerminalClaimBinding binding = TerminalClaimBinding.at(
                claims.at(block.getWorld().getUID(), block.getX(), block.getZ(), now));
        if (!blocks.write(block, data) || !blocks.writeClaim(block, binding)) {
            logger.warning("Placed Auto-Sell Terminal at " + describe(block) + " is not a barrel; not marked");
            return;
        }
        // GC-308 (MS-85): the item leaves the player (player data) and the barrel appears (world data).
        // Record the placement with the player first, so a crash between the two saves can be undone.
        Player player = event.getPlayer();
        boolean consumesItem = player.getGameMode() != GameMode.CREATIVE;
        if (consumesItem) {
            journal.add(player, new PendingPlacements.Placement(data.terminalId(), block.getWorld().getUID(),
                    block.getX(), block.getY(), block.getZ()));
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!blocks.read(block).isTerminal() && blocks.write(block, data) && blocks.writeClaim(block, binding)) {
                logger.warning("Auto-Sell Terminal mark at " + describe(block) + " was lost after placing; written again");
            }
            // A player who quit since the placement was settled by onQuit.
            if (consumesItem && player.isOnline()) {
                journal.settle(player);
            }
        });
    }

    // Runs before the server saves the quitting player, so the cleared records are what gets saved.
    @EventHandler(priority = EventPriority.MONITOR)
    void onQuit(PlayerQuitEvent event) {
        journal.settle(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        TerminalBlockData.Decoded decoded = blocks.read(block);
        if (!decoded.isTerminal() || !(block.getState(false) instanceof Barrel barrel)) {
            return;
        }
        if (decoded instanceof TerminalBlockData.Decoded.Corrupt corrupt) {
            logger.warning("Breaking an Auto-Sell Terminal with unreadable data at " + describe(block)
                    + " (" + corrupt.reason() + "); dropping it as a terminal");
        }

        Inventory stock = barrel.getInventory();
        List<ItemStack> items = Arrays.stream(stock.getContents())
                .filter(item -> item != null && !item.isEmpty())
                .map(ItemStack::clone)
                .toList();
        stock.clear();
        event.setDropItems(false);

        World world = block.getWorld();
        Location center = block.getLocation().toCenterLocation();
        if (event.getPlayer().getGameMode() != GameMode.CREATIVE) {
            world.dropItemNaturally(center, factory.create(TerminalItems.AUTO_SELL_TERMINAL));
        }
        items.forEach(item -> world.dropItemNaturally(center, item));
        // GC-308 (MS-85): the removed barrel and the dropped items are both world data, but the server
        // writes blocks and entities to different files whenever it likes. Save them together now,
        // after the block is gone, so a crash cannot keep one without the other.
        plugin.getServer().getScheduler().runTask(plugin, () -> world.save(true));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onJoin(PlayerJoinEvent event) {
        journal.recover(event.getPlayer());
    }

    private static String describe(Block block) {
        return block.getWorld().getName() + " " + block.getX() + "," + block.getY() + "," + block.getZ();
    }
}
