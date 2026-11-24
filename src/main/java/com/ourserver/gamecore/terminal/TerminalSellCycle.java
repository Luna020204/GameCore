package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.command.SellableItems;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import com.ourserver.gamecore.economy.MarketResource;
import com.ourserver.gamecore.economy.Reason;
import com.ourserver.gamecore.economy.SaleResult;
import com.ourserver.gamecore.economy.SellService;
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
import org.bukkit.persistence.PersistentDataType;
import com.google.common.hash.Hashing;
import java.util.HashMap;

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
 * A sale reserves the original stacks in the barrel until its ledger outcome is known.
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
    // Told on the main thread of every sale that paid and was saved; only shows SOLD! on the terminal.
    private java.util.function.Consumer<Location> soldListener = place -> { };

    private final com.ourserver.gamecore.claims.ClaimIndex claims;
    private final com.ourserver.gamecore.admin.AutoSellSwitch autoSell;

    TerminalSellCycle(Plugin plugin, TerminalBlocks blocks, com.ourserver.gamecore.claims.ClaimIndex claims,
                      CustomItemIdentifier identifier, SellableItems sellable,
                      SellService sales, com.ourserver.gamecore.admin.AutoSellSwitch autoSell) {
        this.autoSell = Objects.requireNonNull(autoSell, "autoSell");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
        this.sellable = Objects.requireNonNull(sellable, "sellable");
        this.sales = Objects.requireNonNull(sales, "sales");
        this.logger = plugin.getLogger();
    }

    /** Who to tell when a terminal's sale has paid and its barrel was saved without the sold stock. */
    void onSold(java.util.function.Consumer<Location> listener) {
        this.soldListener = Objects.requireNonNull(listener, "listener");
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
            List<Runnable> payments = new ArrayList<>();
            for (Chunk chunk : world.getLoadedChunks()) {
                for (BlockState state : chunk.getTileEntities(block -> block.getType() == Material.BARREL, false)) {
                    if (state instanceof Barrel barrel) {
                        try {
                            prepare(barrel, payments);
                        } catch (RuntimeException e) {
                            logger.log(Level.SEVERE, "Cannot prepare terminal sale at " + barrel.getLocation(), e);
                        }
                    }
                }
            }
            if (!payments.isEmpty()) {
                // Paper waits for the chunk writer. A restart must see the reservation before SQLite can pay.
                try {
                    world.save(true);
                } catch (RuntimeException failure) {
                    logger.log(Level.SEVERE, "Terminal reservations could not be flushed in " + world.getName(), failure);
                    continue;
                }
                payments.forEach(Runnable::run);
            }
        }
    }

    private void prepare(Barrel barrel, List<Runnable> payments) {
        if (!(blocks.read(barrel) instanceof TerminalBlockData.Decoded.Terminal terminal)) return;
        TerminalBlockData data = terminal.data();
        if (selling.contains(data.terminalId())) return;
        var pdc = barrel.getPersistentDataContainer();
        ReservedSale sale;
        if (pdc.has(blocks.reservationKey)) {
            sale = ReservedSale.decode(pdc.get(blocks.reservationKey, PersistentDataType.STRING));
        } else {
            // GDD 6.2 emergency stop: no new sales. A reservation above still finishes, so no stock stays locked.
            if (!autoSell.allowsNewSales()) return;
            if (!shouldSell(plugin.getServer().getPlayer(data.registeredOwner()) != null,
                    blocks.readStatus(barrel).paused(), false)) return;
            if (!claimAllowsSelling(barrel)) return;
            Map<Integer, String> slots = new HashMap<>();
            Map<MarketResource, Long> quantities = new EnumMap<>(MarketResource.class);
            ItemStack[] stock = barrel.getInventory().getContents();
            for (int slot = 0; slot < stock.length; slot++) {
                ItemStack item = stock[slot];
                if (item == null || item.isEmpty()) continue;
                var found = sellable.classify(item.getType(), item.getAmount(), identifier.identify(item))
                        .filter(entry -> sales.buys(entry.resource()));
                if (found.isPresent()) {
                    slots.put(slot, fingerprint(item));
                    quantities.merge(found.get().resource(), found.get().rawQuantity(), Math::addExact);
                }
            }
            if (slots.isEmpty()) return;
            sale = new ReservedSale(UUID.randomUUID(), data.payoutRecipient(), slots, quantities);
            Barrel snapshot = (Barrel) barrel.getBlock().getState();
            snapshot.getPersistentDataContainer().set(blocks.reservationKey, PersistentDataType.STRING, sale.encode());
            if (!snapshot.update(false, false)) return;
        }
        if (!matches(barrel.getInventory(), sale)) {
            logger.severe("Reserved stock mismatch for sale " + sale.id() + " at " + barrel.getLocation());
            return;
        }
        Location place = barrel.getLocation();
        payments.add(() -> submit(data.terminalId(), place, sale));
    }

    private static String fingerprint(ItemStack item) {
        return Hashing.sha256().hashBytes(item.serializeAsBytes()).toString();
    }

    private static boolean matches(Inventory inventory, ReservedSale sale) {
        return sale.slots().entrySet().stream().allMatch(entry -> {
            ItemStack item = inventory.getItem(entry.getKey());
            return item != null && !item.isEmpty() && fingerprint(item).equals(entry.getValue());
        });
    }

    private void submit(UUID terminalId, Location place, ReservedSale sale) {
        if (!selling.add(terminalId)) return;
        CompletableFuture<SaleResult> future;
        try {
            future = sales.sell(sale.transaction(), sale.recipient(), sale.quantities(), REASON);
        } catch (RuntimeException e) {
            future = CompletableFuture.failedFuture(e);
        }
        future.whenComplete((result, failure) -> {
            if (!completions.add(() -> {
                selling.remove(terminalId);
                if (failure != null) {
                    logger.log(Level.WARNING, "Will retry reserved sale " + sale.id(), failure);
                    return;
                }
                finish(terminalId, place, sale, result);
            })) return;
            try {
                plugin.getServer().getScheduler().runTask(plugin, completions::drain);
            } catch (IllegalPluginAccessException disabled) {
                // Shutdown drains the queue. Later results are recovered from the barrel.
            }
        });
    }

    private void finish(UUID terminalId, Location place, ReservedSale sale, SaleResult result) {
        World world = place.getWorld();
        if (world == null || !world.isChunkLoaded(place.getBlockX() >> 4, place.getBlockZ() >> 4)) return;
        if (!(place.getBlock().getState() instanceof Barrel snapshot)
                || !(blocks.read(snapshot) instanceof TerminalBlockData.Decoded.Terminal terminal)
                || !terminal.data().terminalId().equals(terminalId)) return;
        var pdc = snapshot.getPersistentDataContainer();
        if (!sale.encode().equals(pdc.get(blocks.reservationKey, PersistentDataType.STRING))
                || !matches(snapshot.getSnapshotInventory(), sale)) return;
        var entry = switch (result) {
            case SaleResult.Sold sold -> sold.entry();
            case SaleResult.AlreadySold already -> already.entry();
            case SaleResult.Rejected ignored -> null;
        };
        if (entry != null) {
            sale.slots().keySet().forEach(slot -> snapshot.getSnapshotInventory().clear(slot));
            blocks.storeStatus(snapshot, blocks.readStatus(snapshot).withSale(entry.amount().minor(), entry.createdAt()));
        }
        pdc.remove(blocks.reservationKey);
        boolean saved = snapshot.update(false, false);
        if (TerminalNeon.announcesSale(saved, entry == null ? java.util.OptionalLong.empty()
                : java.util.OptionalLong.of(entry.amount().minor()))) {
            try {
                soldListener.accept(place);
            } catch (RuntimeException e) {
                logger.log(Level.WARNING, "Terminal display could not show the sale at " + place, e);
            }
        }
    }

    /** A terminal sells when its Registered Owner is online, it is not paused, and no sale is running. */
    // GDD 4.4: a terminal of a claim stops when that claim expires, and a new claim over it does not
    // restore it. A terminal placed before bindings existed is bound now, to where it stands.
    private boolean claimAllowsSelling(Barrel barrel) {
        long now = System.currentTimeMillis();
        var binding = blocks.readClaim(barrel);
        if (binding.isEmpty()) {
            TerminalClaimBinding adopted = TerminalClaimBinding.at(
                    claims.at(barrel.getWorld().getUID(), barrel.getX(), barrel.getZ(), now));
            blocks.writeClaim(barrel.getBlock(), adopted);
            binding = java.util.Optional.of(adopted);
        }
        UUID claimId = binding.get().claimId();
        return binding.get().allowsSelling(claimId == null ? java.util.Optional.empty() : claims.byId(claimId), now);
    }

    static boolean shouldSell(boolean ownerOnline, boolean paused, boolean saleRunning) {
        return ownerOnline && !paused && !saleRunning;
    }

}
