package com.ourserver.gamecore.compression;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.ItemStack;

import java.util.Objects;

/**
 * Fired on the main thread after a player has crafted a condensed item and received it.
 *
 * <p>Condensing cancels the vanilla {@code CraftItemEvent} and crafts one tick later (see
 * {@link CompressionCraftListener}), so listeners that skip cancelled events never see it. This
 * event is the one place that says a condensed item was actually made. It is informational and
 * cannot be cancelled.
 */
public final class CondensedCraftEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final ItemStack result;

    public CondensedCraftEvent(Player player, ItemStack result) {
        this.player = Objects.requireNonNull(player, "player");
        this.result = Objects.requireNonNull(result, "result").clone();
    }

    public Player getPlayer() {
        return player;
    }

    /** A copy of the item the player received. */
    public ItemStack getResult() {
        return result.clone();
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
