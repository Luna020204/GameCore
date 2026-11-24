package com.ourserver.gamecore.compression;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * One player's open Crafter Control menu. It holds only where the Crafter is and who looks: the mode,
 * the claim and the grid are read from the block again on every click and refresh, never kept here.
 * Its inventory holds display items only; every click and drag on it is cancelled.
 */
final class CrafterControlMenu implements InventoryHolder {

    private final CrafterCraftQueue.Position crafter;
    private final UUID viewer;
    private final Inventory inventory;

    CrafterControlMenu(CrafterCraftQueue.Position crafter, UUID viewer, Function<CrafterControlMenu, Inventory> create) {
        this.crafter = Objects.requireNonNull(crafter, "crafter");
        this.viewer = Objects.requireNonNull(viewer, "viewer");
        this.inventory = Objects.requireNonNull(create.apply(this), "inventory");
    }

    CrafterCraftQueue.Position crafter() {
        return crafter;
    }

    UUID viewer() {
        return viewer;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
