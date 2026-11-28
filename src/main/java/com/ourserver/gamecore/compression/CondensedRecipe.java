package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemDefinition;
import java.util.List;
import java.util.Objects;

/**
 * The Tier 1 compression recipe for one resource: all nine slots of a 3x3 crafting grid hold
 * exactly {@code inputAmount / 9} vanilla raw items (64 for 576), and nothing else. Only then
 * does compression take priority over the vanilla recipe for the same items (a bone block for
 * bone meal); any other grid is left to vanilla.
 *
 * <p>Raw items must be plain vanilla items. A renamed vanilla item still counts, but no custom
 * item does, condensed items included.
 */
final class CondensedRecipe {

    static final int GRID_SLOTS = 9;

    static final CondensedRecipe CONDENSED_BONE_MEAL = new CondensedRecipe(
            new CompressionVariant(CompressionResource.BONE_MEAL, CompressionTier.TIER_1),
            CompressionItems.CONDENSED_BONE_MEAL);

    /** One recipe per enabled condensed item, in enabled order. */
    static List<CondensedRecipe> all() {
        List<CondensedRecipe> recipes = new java.util.ArrayList<>();
        CompressionItems.definitions().forEach((variant, definition) -> recipes.add(
                variant.equals(CONDENSED_BONE_MEAL.variant()) ? CONDENSED_BONE_MEAL : new CondensedRecipe(variant, definition)));
        return List.copyOf(recipes);
    }

    private final CompressionVariant variant;
    private final CustomItemDefinition result;
    private final int perSlot;

    CondensedRecipe(CompressionVariant variant, CustomItemDefinition result) {
        this.variant = Objects.requireNonNull(variant, "variant");
        this.result = Objects.requireNonNull(result, "result");
        if (variant.tier() != CompressionTier.TIER_1) {
            throw new IllegalArgumentException("Only Tier 1 is crafted from raw items: " + variant);
        }
        int input = variant.tier().inputAmount();
        if (input % GRID_SLOTS != 0) {
            throw new IllegalArgumentException(input + " raw items do not split evenly over " + GRID_SLOTS + " slots");
        }
        this.perSlot = input / GRID_SLOTS;
    }

    CompressionVariant variant() {
        return variant;
    }

    CustomItemDefinition result() {
        return result;
    }

    /** Raw items each slot must hold. */
    int perSlot() {
        return perSlot;
    }

    /** Matches the grid, slot by slot in grid order; the first slot that fails decides the reason. */
    Match match(List<MatrixSlot> grid) {
        Objects.requireNonNull(grid, "grid");
        if (grid.size() != GRID_SLOTS) {
            return new Match.Mismatch(Reason.NOT_A_3X3_GRID, -1);
        }
        for (int slot = 0; slot < GRID_SLOTS; slot++) {
            Reason reason = check(Objects.requireNonNull(grid.get(slot), "grid slot " + slot));
            if (reason != null) {
                return new Match.Mismatch(reason, slot);
            }
        }
        return new Match.Matched();
    }

    private Reason check(MatrixSlot slot) {
        if (slot.isEmpty()) {
            return Reason.EMPTY_SLOT;
        }
        if (slot.material() != variant.resource().rawMaterial()) {
            return Reason.WRONG_MATERIAL;
        }
        if (slot.custom()) {
            return Reason.CUSTOM_ITEM;
        }
        if (slot.amount() != perSlot) {
            return Reason.WRONG_AMOUNT;
        }
        return null;
    }

    sealed interface Match {

        boolean matched();

        record Matched() implements Match {
            @Override
            public boolean matched() {
                return true;
            }
        }

        /** @param slot the grid slot (0 to 8) that failed, or -1 when the grid itself is wrong */
        record Mismatch(Reason reason, int slot) implements Match {

            public Mismatch {
                Objects.requireNonNull(reason, "reason");
            }

            @Override
            public boolean matched() {
                return false;
            }
        }
    }

    enum Reason {
        /** Not nine slots, for example the 2x2 inventory grid. */
        NOT_A_3X3_GRID,
        EMPTY_SLOT,
        WRONG_MATERIAL,
        /** The raw material, but carrying custom item data (a condensed item, for example). */
        CUSTOM_ITEM,
        /** The raw material, but not exactly the amount each slot needs. */
        WRONG_AMOUNT
    }
}
