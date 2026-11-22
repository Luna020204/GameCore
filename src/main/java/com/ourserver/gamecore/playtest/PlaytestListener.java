package com.ourserver.gamecore.playtest;

import com.ourserver.gamecore.common.item.CustomItemDefinition;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import com.ourserver.gamecore.compression.CompressionItems;
import com.ourserver.gamecore.compression.CondensedCraftEvent;
import com.ourserver.gamecore.terminal.TerminalItems;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.inventory.ItemStack;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Records the playtest milestones that no other table holds: crafting a Condensed Bone Meal or an
 * Auto-Sell Terminal, and placing a terminal. Runs at MONITOR, after any other plugin could still
 * cancel the event. Only genuine custom items count. Each player and milestone is written once per
 * server run at most; the table keeps the earliest time across runs.
 */
public final class PlaytestListener implements Listener {

    private final PlaytestLog log;
    private final CustomItemIdentifier identifier;
    private final Logger logger;
    private final Set<String> written = ConcurrentHashMap.newKeySet();

    public PlaytestListener(PlaytestLog log, CustomItemIdentifier identifier, Logger logger) {
        this.log = Objects.requireNonNull(log, "log");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (is(event.getInventory().getResult(), TerminalItems.AUTO_SELL_TERMINAL)) {
            reach(player.getUniqueId(), PlaytestMilestone.TERMINAL_CRAFTED);
        }
    }

    // Condensing cancels the vanilla craft event and crafts a tick later, so it is seen only here.
    @EventHandler(priority = EventPriority.MONITOR)
    void onCondensed(CondensedCraftEvent event) {
        if (is(event.getResult(), CompressionItems.CONDENSED_BONE_MEAL)) {
            reach(event.getPlayer().getUniqueId(), PlaytestMilestone.CONDENSED_BONE_MEAL);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent event) {
        if (is(event.getItemInHand(), TerminalItems.AUTO_SELL_TERMINAL)) {
            reach(event.getPlayer().getUniqueId(), PlaytestMilestone.TERMINAL_PLACED);
        }
    }

    private boolean is(ItemStack item, CustomItemDefinition definition) {
        if (item == null || item.isEmpty()) {
            return false;
        }
        return identifier.identify(item) instanceof CustomItemIdentification.Valid valid
                && valid.definition().equals(definition);
    }

    private void reach(UUID player, PlaytestMilestone milestone) {
        String key = player + "/" + milestone.code();
        if (!written.add(key)) {
            return;
        }
        log.reach(player, milestone).whenComplete((first, failure) -> {
            if (failure != null) {
                // Try again the next time; a metric is never worth more than a log line.
                written.remove(key);
                logger.log(Level.WARNING, "Could not record playtest milestone " + milestone.code(), failure);
            }
        });
    }
}
