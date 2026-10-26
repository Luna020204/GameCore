package com.ourserver.gamecore.compression;

import org.bukkit.Material;
import java.util.Objects;

/**
 * What one crafting grid slot holds, reduced to what {@link CondensedRecipe} decides on. It takes
 * no ItemStack, so the recipe can be tested without a server.
 *
 * @param material the item's material, {@link Material#AIR} for an empty slot
 * @param amount   the stack size, 0 for an empty slot
 * @param custom   whether the item carries GameCore custom item data. Any identification other
 *                 than NotCustom counts, so a damaged custom item is not taken as raw material.
 *                 A vanilla item that was only renamed is not custom.
 */
record MatrixSlot(Material material, int amount, boolean custom) {

    static final MatrixSlot EMPTY = new MatrixSlot(Material.AIR, 0, false);

    MatrixSlot {
        Objects.requireNonNull(material, "material");
        if (amount < 0) {
            throw new IllegalArgumentException("amount must not be negative: " + amount);
        }
    }

    static MatrixSlot vanilla(Material material, int amount) {
        return new MatrixSlot(material, amount, false);
    }

    boolean isEmpty() {
        // An empty grid slot is null or AIR; the listener turns both into EMPTY.
        return amount == 0 || material == Material.AIR;
    }
}
