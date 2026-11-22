package com.ourserver.gamecore.compression;

import java.util.List;
import java.util.Objects;

/**
 * One condensed craft, run on the main thread in a single go: check the grid again, check
 * there is room for the result, empty the grid, hand the result over. If handing it over fails,
 * the grid is put back as it was. Nothing is ever dropped on the ground.
 *
 * <p>It works on {@link Grid} and {@link Delivery} rather than inventories, so the order of the
 * steps can be tested without a server.
 */
final class CondensedCraft {

    private CondensedCraft() {
    }

    /** The crafting grid. */
    interface Grid<S> {

        List<MatrixSlot> slots();

        /** A copy of what the grid holds now, for {@link #restore}. */
        S snapshot();

        void clear();

        void restore(S snapshot);
    }

    /** Where the result goes: the cursor or the player's inventory. */
    interface Delivery {

        /** Whether the result fits, checked before anything is taken from the grid. */
        boolean hasRoom();

        /** Hands the result over. False if it did not fit after all; nothing was handed over then. */
        boolean deliver();
    }

    enum Outcome {
        CRAFTED,
        /** The grid no longer matches, for example because a click before this one used it up. */
        GRID_CHANGED,
        NO_ROOM,
        /** The result did not fit after all; the grid was put back. */
        DELIVERY_FAILED
    }

    static <S> Outcome run(CondensedRecipe recipe, Grid<S> grid, Delivery delivery) {
        Objects.requireNonNull(recipe, "recipe");
        Objects.requireNonNull(grid, "grid");
        Objects.requireNonNull(delivery, "delivery");
        if (!recipe.match(grid.slots()).matched()) {
            return Outcome.GRID_CHANGED;
        }
        if (!delivery.hasRoom()) {
            return Outcome.NO_ROOM;
        }
        S before = grid.snapshot();
        grid.clear();
        boolean delivered;
        try {
            delivered = delivery.deliver();
        } catch (RuntimeException | Error e) {
            grid.restore(before);
            throw e;
        }
        if (!delivered) {
            grid.restore(before);
            return Outcome.DELIVERY_FAILED;
        }
        return Outcome.CRAFTED;
    }

    /**
     * Whether the cursor can take one more result: it is empty, or it holds the same item and
     * is not a full stack yet.
     */
    static boolean cursorHasRoom(boolean cursorEmpty, boolean sameItem, int cursorAmount, int maxStackSize) {
        return cursorEmpty || (sameItem && cursorAmount < maxStackSize);
    }
}
