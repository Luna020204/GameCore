package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.compression.CondensedRecipe.Match;
import com.ourserver.gamecore.compression.CondensedRecipe.Reason;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CondensedRecipeTest {

    private static final CondensedRecipe RECIPE = CondensedRecipe.CONDENSED_BONE_MEAL;
    private static final MatrixSlot FULL = MatrixSlot.vanilla(Material.BONE_MEAL, 64);

    private static List<MatrixSlot> fullGrid() {
        return new ArrayList<>(Collections.nCopies(9, FULL));
    }

    private static List<MatrixSlot> fullGridWith(int slot, MatrixSlot replacement) {
        List<MatrixSlot> grid = fullGrid();
        grid.set(slot, replacement);
        return grid;
    }

    private static void assertMismatch(Reason reason, int slot, Match match) {
        Match.Mismatch mismatch = assertInstanceOf(Match.Mismatch.class, match);
        assertEquals(reason, mismatch.reason());
        assertEquals(slot, mismatch.slot());
        assertFalse(match.matched());
    }

    @Test
    void condensedBoneMealTakesSixtyFourPerSlot() {
        assertEquals(64, RECIPE.perSlot());
        assertEquals(CompressionTier.TIER_1.rawAmount(), (long) RECIPE.perSlot() * CondensedRecipe.GRID_SLOTS);
        assertSame(CompressionItems.CONDENSED_BONE_MEAL, RECIPE.result());
    }

    @Test
    void nineFullStacksOfVanillaBoneMealMatch() {
        Match match = RECIPE.match(fullGrid());

        assertInstanceOf(Match.Matched.class, match);
        assertTrue(match.matched());
    }

    @Test
    void renamedVanillaBoneMealCountsAsRaw() {
        // A renamed vanilla item has no custom item data, so the listener reports custom = false.
        assertTrue(RECIPE.match(fullGridWith(4, new MatrixSlot(Material.BONE_MEAL, 64, false))).matched());
    }

    @Test
    void oneSlotShortDoesNotMatch() {
        // 575 in total.
        assertMismatch(Reason.WRONG_AMOUNT, 8, RECIPE.match(fullGridWith(8, MatrixSlot.vanilla(Material.BONE_MEAL, 63))));
    }

    @Test
    void sixtyThreeEverywhereDoesNotMatch() {
        List<MatrixSlot> grid = Collections.nCopies(9, MatrixSlot.vanilla(Material.BONE_MEAL, 63));

        assertMismatch(Reason.WRONG_AMOUNT, 0, RECIPE.match(grid));
    }

    @Test
    void oneBoneMealPerSlotDoesNotMatch() {
        // The vanilla bone block layout.
        List<MatrixSlot> grid = Collections.nCopies(9, MatrixSlot.vanilla(Material.BONE_MEAL, 1));

        assertMismatch(Reason.WRONG_AMOUNT, 0, RECIPE.match(grid));
    }

    @Test
    void anEmptySlotDoesNotMatch() {
        assertMismatch(Reason.EMPTY_SLOT, 3, RECIPE.match(fullGridWith(3, MatrixSlot.EMPTY)));
    }

    @Test
    void airWithAnAmountCountsAsEmpty() {
        assertMismatch(Reason.EMPTY_SLOT, 2, RECIPE.match(fullGridWith(2, MatrixSlot.vanilla(Material.AIR, 1))));
    }

    @Test
    void anEmptyGridDoesNotMatch() {
        assertMismatch(Reason.EMPTY_SLOT, 0, RECIPE.match(Collections.nCopies(9, MatrixSlot.EMPTY)));
    }

    @Test
    void anotherMaterialDoesNotMatch() {
        assertMismatch(Reason.WRONG_MATERIAL, 5, RECIPE.match(fullGridWith(5, MatrixSlot.vanilla(Material.BONE, 64))));
    }

    @Test
    void aCondensedItemAmongTheRawItemsDoesNotMatch() {
        // A Condensed Bone Meal is a BONE_MEAL stack with custom item data.
        assertMismatch(Reason.CUSTOM_ITEM, 7, RECIPE.match(fullGridWith(7, new MatrixSlot(Material.BONE_MEAL, 64, true))));
    }

    @Test
    void customBoneMealIsRejectedWhateverItsAmount() {
        assertMismatch(Reason.CUSTOM_ITEM, 0, RECIPE.match(fullGridWith(0, new MatrixSlot(Material.BONE_MEAL, 1, true))));
    }

    @Test
    void aTwoByTwoGridDoesNotMatch() {
        assertMismatch(Reason.NOT_A_3X3_GRID, -1, RECIPE.match(Collections.nCopies(4, FULL)));
    }

    @Test
    void tenSlotsDoNotMatch() {
        assertMismatch(Reason.NOT_A_3X3_GRID, -1, RECIPE.match(Collections.nCopies(10, FULL)));
    }

    @Test
    void theFirstFailingSlotDecidesTheReason() {
        List<MatrixSlot> grid = fullGrid();
        grid.set(1, MatrixSlot.vanilla(Material.BONE_MEAL, 10));
        grid.set(6, MatrixSlot.EMPTY);

        assertMismatch(Reason.WRONG_AMOUNT, 1, RECIPE.match(grid));
    }

    @Test
    void nullGridOrSlotIsRejected() {
        assertThrows(NullPointerException.class, () -> RECIPE.match(null));
        assertThrows(NullPointerException.class, () -> RECIPE.match(fullGridWith(4, null)));
    }

    @Test
    void onlyTierOneIsCraftedFromRawItems() {
        CompressionVariant ironT2 = new CompressionVariant(CompressionResource.IRON, CompressionTier.TIER_2);

        assertThrows(IllegalArgumentException.class,
                () -> new CondensedRecipe(ironT2, CompressionItems.CONDENSED_BONE_MEAL));
    }

    @Test
    void slotRejectsBadValues() {
        assertThrows(NullPointerException.class, () -> new MatrixSlot(null, 1, false));
        assertThrows(IllegalArgumentException.class, () -> MatrixSlot.vanilla(Material.BONE_MEAL, -1));
        assertTrue(MatrixSlot.EMPTY.isEmpty());
        assertFalse(FULL.isEmpty());
    }
}
