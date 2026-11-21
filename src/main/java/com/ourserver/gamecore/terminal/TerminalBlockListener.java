package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.common.item.CustomItemFactory;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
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

    TerminalBlockListener(Plugin plugin, TerminalBlocks blocks, com.ourserver.gamecore.claims.ClaimIndex claims,
                          CustomItemIdentifier identifier,
                          CustomItemFactory factory) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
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
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!blocks.read(block).isTerminal() && blocks.write(block, data) && blocks.writeClaim(block, binding)) {
                logger.warning("Auto-Sell Terminal mark at " + describe(block) + " was lost after placing; written again");
            }
        });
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
    }

    private static String describe(Block block) {
        return block.getWorld().getName() + " " + block.getX() + "," + block.getY() + "," + block.getZ();
    }
}
