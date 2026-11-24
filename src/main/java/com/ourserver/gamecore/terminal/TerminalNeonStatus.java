package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.admin.AutoSellSwitch;
import com.ourserver.gamecore.claims.ClaimIndex;
import com.ourserver.gamecore.command.SellableItems;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import com.ourserver.gamecore.economy.SellService;
import org.bukkit.Server;
import org.bukkit.block.Barrel;
import org.bukkit.inventory.ItemStack;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Reads a placed terminal the way {@link TerminalSellCycle} decides to sell, without changing anything:
 * which items the server buys, and whether a sale could run now. Main thread; only the barrel, the
 * in-memory claim index and online players are read, never the database.
 */
final class TerminalNeonStatus {

    private final Server server;
    private final TerminalBlocks blocks;
    private final ClaimIndex claims;
    private final CustomItemIdentifier identifier;
    private final SellableItems sellable;
    private final SellService sales;
    private final AutoSellSwitch autoSell;

    TerminalNeonStatus(Server server, TerminalBlocks blocks, ClaimIndex claims, CustomItemIdentifier identifier,
                       SellableItems sellable, SellService sales, AutoSellSwitch autoSell) {
        this.server = Objects.requireNonNull(server, "server");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
        this.sellable = Objects.requireNonNull(sellable, "sellable");
        this.sales = Objects.requireNonNull(sales, "sales");
        this.autoSell = Objects.requireNonNull(autoSell, "autoSell");
    }

    TerminalNeon.Status read(Barrel barrel) {
        TerminalNeon.Stock stock = TerminalNeon.stock(
                Arrays.stream(barrel.getInventory().getContents()).filter(item -> item != null && !item.isEmpty()).toList(),
                this::sellable);
        boolean reserved = barrel.getPersistentDataContainer().has(blocks.reservationKey);
        if (!(blocks.read(barrel) instanceof TerminalBlockData.Decoded.Terminal terminal)) {
            return new TerminalNeon.Status(stock, false, reserved);
        }
        boolean canSell = autoSell.allowsNewSales()
                && TerminalSellCycle.shouldSell(server.getPlayer(terminal.data().registeredOwner()) != null,
                        blocks.readStatus(barrel).paused(), false)
                && claimAllowsSelling(barrel);
        return new TerminalNeon.Status(stock, canSell, reserved);
    }

    // The same test as TerminalSellCycle#prepare, item by item.
    private boolean sellable(ItemStack item) {
        return sellable.classify(item.getType(), item.getAmount(), identifier.identify(item))
                .filter(entry -> sales.buys(entry.resource()))
                .isPresent();
    }

    // TerminalSellCycle's claim rule, read only: a terminal placed before bindings existed is bound by the
    // sell cycle; here it is judged as it would be bound, and nothing is written.
    private boolean claimAllowsSelling(Barrel barrel) {
        long now = System.currentTimeMillis();
        TerminalClaimBinding binding = blocks.readClaim(barrel).orElseGet(() -> TerminalClaimBinding.at(
                claims.at(barrel.getWorld().getUID(), barrel.getX(), barrel.getZ(), now)));
        UUID claimId = binding.claimId();
        return binding.allowsSelling(claimId == null ? Optional.empty() : claims.byId(claimId), now);
    }
}
