package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.command.SellableItems;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import com.ourserver.gamecore.economy.MarketResource;
import com.ourserver.gamecore.economy.Reason;
import com.ourserver.gamecore.economy.SaleResult;
import com.ourserver.gamecore.economy.SellService;
import com.ourserver.gamecore.economy.TransactionId;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.block.BlockState;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The Auto-Sell Terminal sell cycle (GC-306, GDD 4.3). Every 60 seconds, each terminal in a loaded
 * chunk whose Registered Owner is online sells what it can from its 27 slots through
 * {@link SellService}, the same service as {@code /sell}, and its Payout Recipient is paid.
 *
 * <ul>
 *   <li>Only loaded chunks are visited, and only at that moment: an unloaded chunk or an offline
 *       owner sells nothing, and nothing is sold later to make up for it.</li>
 *   <li>The sellable stacks are taken out of the barrel on the main thread before the payout, so a
 *       hopper or a player can never take or sell them twice. Items the server does not buy stay.</li>
 *   <li>Refused (too small, wallet refused): the items go back into the barrel, or drop at its place
 *       if it was broken or is full.</li>
 *   <li>Failed: retried once with the same transaction ID, which never pays twice. If that fails too,
 *       the items are kept back and logged for an admin, as for {@code /sell} (risk M1-M3 in
 *       docs/market.md).</li>
 *   <li>A terminal has at most one sale running; paused and corrupt terminals are skipped. A
 *       sale's amount and time are kept on the terminal for {@code /terminal info}.</li>
 * </ul>
 */
final class TerminalSellCycle implements Runnable {

    /** GDD 4.3: a terminal sells every 60 seconds. */
    static final long INTERVAL_TICKS = 60L * 20L;
    static final Reason REASON = Reason.of("terminal.sell");

    private final Plugin plugin;
    private final TerminalBlocks blocks;
    private final CustomItemIdentifier identifier;
    private final SellableItems sellable;
    private final SellService sales;
    private final Logger logger;
    private final Set<UUID> selling = new HashSet<>();
    private final TerminalSaleCompletions completions = new TerminalSaleCompletions();
    private BukkitTask task;

    TerminalSellCycle(Plugin plugin, TerminalBlocks blocks, CustomItemIdentifier identifier, SellableItems sellable,
                      SellService sales) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
        this.sellable = Objects.requireNonNull(sellable, "sellable");
        this.sales = Objects.requireNonNull(sales, "sales");
        this.logger = plugin.getLogger();
    }

    void start() {
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this, INTERVAL_TICKS, INTERVAL_TICKS);
    }

    void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    void finishShutdown() {
        completions.close();
        completions.drain();
    }

    @Override
    public void run() {
        for (World world : plugin.getServer().getWorlds()) {
            for (Chunk chunk : world.getLoadedChunks()) {
                for (BlockState state : chunk.getTileEntities(block -> block.getType() == Material.BARREL, false)) {
                    if (state instanceof Barrel barrel) {
                        sellFrom(barrel);
                    }
                }
            }
        }
    }

    private void sellFrom(Barrel barrel) {
        if (!(blocks.read(barrel) instanceof TerminalBlockData.Decoded.Terminal terminal)) {
            return; // a plain barrel, or a corrupt terminal that is protected but never sells
        }
        TerminalBlockData data = terminal.data();
        if (!shouldSell(plugin.getServer().getPlayer(data.registeredOwner()) != null,
                blocks.readStatus(barrel).paused(), selling.contains(data.terminalId()))) {
            return;
        }
        Inventory stock = barrel.getInventory();
        List<ItemStack> taken = new ArrayList<>();
        Map<MarketResource, Long> quantities = new EnumMap<>(MarketResource.class);
        ItemStack[] contents = stock.getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (item == null || item.isEmpty()) {
                continue;
            }
            var found = sellable.classify(item.getType(), item.getAmount(), identifier.identify(item))
                    .filter(sale -> sales.buys(sale.resource()));
            if (found.isPresent()) {
                taken.add(item.clone());
                quantities.merge(found.get().resource(), found.get().rawQuantity(), Math::addExact);
                stock.setItem(slot, null);
            }
        }
        if (taken.isEmpty()) {
            return;
        }
        selling.add(data.terminalId());
        Location place = barrel.getLocation();
        TransactionId transaction = TransactionId.of("terminal:" + UUID.randomUUID());
        sell(data, place, transaction, quantities, taken, true);
    }

    private void sell(TerminalBlockData data, Location place, TransactionId transaction,
                      Map<MarketResource, Long> quantities, List<ItemStack> taken, boolean firstTry) {
        CompletableFuture<SaleResult> future;
        try {
            future = sales.sell(transaction, data.payoutRecipient(), quantities, REASON);
        } catch (RuntimeException e) {
            future = CompletableFuture.failedFuture(e);
        }
        String terminalLocation = describe(place);
        String removedStock = describe(taken);
        future.whenComplete((result, failure) -> {
            if (!completions.add(() -> finish(data, place, transaction, quantities, taken, result, failure, firstTry))) {
                if (failure != null || result instanceof SaleResult.Rejected) {
                    logger.log(Level.SEVERE, "Terminal " + data.terminalId() + " sale " + transaction.value()
                            + " at " + terminalLocation + " finished after shutdown; check the ledger before returning "
                            + removedStock, failure);
                }
                return;
            }
            try {
                plugin.getServer().getScheduler().runTask(plugin, completions::drain);
            } catch (IllegalPluginAccessException disabled) {
                // onDisable drains these completions on the server thread after closing the database.
            }
        });
    }

    private void finish(TerminalBlockData data, Location place, TransactionId transaction,
                        Map<MarketResource, Long> quantities, List<ItemStack> taken, SaleResult result,
                        Throwable failure, boolean firstTry) {
        if (failure != null) {
            if (firstTry && plugin.isEnabled()) {
                logger.log(Level.WARNING, "Terminal " + data.terminalId() + " sale " + transaction.value()
                        + " failed; retrying with the same transaction ID", failure);
                sell(data, place, transaction, quantities, taken, false);
                return;
            }
            selling.remove(data.terminalId());
            logger.log(Level.SEVERE, "Terminal " + data.terminalId() + " sale " + transaction.value() + " at "
                    + describe(place) + " could not be confirmed; these items were kept back: "
                    + describe(taken) + ". Check the ledger for this transaction ID before returning them.", failure);
            return;
        }
        selling.remove(data.terminalId());
        if (result instanceof SaleResult.Sold sold) {
            recordSale(data, place, sold.total().minor(), sold.entry().createdAt());
        }
        if (result instanceof SaleResult.Rejected rejected) {
            logger.info("Terminal " + data.terminalId() + " at " + describe(place) + " could not sell ("
                    + rejected.reason() + ": " + rejected.detail() + "); its items were put back");
            putBack(data, place, taken);
        }
    }

    // Back into the same terminal if it is still there; whatever does not fit, or everything if it
    // was broken in the meantime, drops at its place.
    private void putBack(TerminalBlockData data, Location place, List<ItemStack> items) {
        World world = place.getWorld();
        if (world == null) {
            logger.severe("Terminal " + data.terminalId() + " is in an unloaded world; could not return " + describe(items));
            return;
        }
        List<ItemStack> leftover = new ArrayList<>(items);
        if (world.getBlockAt(place).getState(false) instanceof Barrel barrel
                && blocks.read(barrel) instanceof TerminalBlockData.Decoded.Terminal terminal
                && terminal.data().terminalId().equals(data.terminalId())) {
            leftover = new ArrayList<>(barrel.getInventory().addItem(items.toArray(ItemStack[]::new)).values());
        }
        Location center = place.toCenterLocation();
        leftover.forEach(item -> world.dropItemNaturally(center, item));
    }

    // For /terminal info. Only if the same terminal is still there; a sale is never undone for this.
    private void recordSale(TerminalBlockData data, Location place, long minor, long at) {
        World world = place.getWorld();
        if (world == null || !world.isChunkLoaded(place.getBlockX() >> 4, place.getBlockZ() >> 4)) {
            return;
        }
        var block = world.getBlockAt(place);
        if (block.getState(false) instanceof Barrel barrel
                && blocks.read(barrel) instanceof TerminalBlockData.Decoded.Terminal terminal
                && terminal.data().terminalId().equals(data.terminalId())) {
            blocks.writeStatus(block, blocks.readStatus(barrel).withSale(minor, at));
        }
    }

    /** A terminal sells when its Registered Owner is online, it is not paused, and no sale is running. */
    static boolean shouldSell(boolean ownerOnline, boolean paused, boolean saleRunning) {
        return ownerOnline && !paused && !saleRunning;
    }

    private static String describe(Location place) {
        return (place.getWorld() == null ? "?" : place.getWorld().getName()) + " "
                + place.getBlockX() + "," + place.getBlockY() + "," + place.getBlockZ();
    }

    private static String describe(List<ItemStack> items) {
        List<String> parts = new ArrayList<>();
        for (ItemStack item : items) {
            parts.add(item.getAmount() + "x " + item.getType().getKey().getKey());
        }
        return String.join(", ", parts);
    }
}
