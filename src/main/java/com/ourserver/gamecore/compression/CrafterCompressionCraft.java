package com.ourserver.gamecore.compression;

import java.util.List;
import java.util.Objects;

/**
 * One Crafter compression craft: 576 raw items out of the grid, one condensed item into the output.
 * No Paper calls; {@link CrafterCompressionListener} supplies the real grid and output.
 *
 * <p>Whether the result arrived is decided by counting it in the output before and after, never by
 * whether the delivery returned normally. That is what keeps a failure from duplicating items:
 *
 * <ul>
 *   <li>One more in the output: crafted, even if the delivery then threw. The grid stays empty;
 *       putting it back would leave both the 576 and the condensed item.</li>
 *   <li>The same count: nothing arrived, so the grid is put back, but only if it is still empty.</li>
 *   <li>Anything else (the count cannot be read, or it moved by more than one): unconfirmed. Nothing
 *       is put back and the Crafter keeps its pending marker, so it stops compressing until an admin
 *       has checked it. A lost craft can be refunded by hand; a duplicated one cannot be found.</li>
 * </ul>
 *
 * The grid is emptied and the pending marker written in one block update, before the delivery.
 * All of this runs on the main thread in one go, but that is not taken as atomic across a crash: the
 * output may be saved in another chunk, or the server may die between the two saves. A Crafter whose
 * marker survives into a later load is reported (see {@link CrafterCompression#pendingRecord}).
 */
final class CrafterCompressionCraft {

    private CrafterCompressionCraft() {
    }

    /** The Crafter's grid. {@code S} is a copy of its items. */
    interface Grid<S> {

        List<MatrixSlot> slots();

        S snapshot();

        /** Empties the grid and writes the pending marker in a single update; false if nothing was written. */
        boolean clearAndMark(int outputBefore);

        /** Puts the items back and removes the marker in a single update, only while the grid is empty. */
        boolean restore(S snapshot);

        /** Removes the pending marker. */
        boolean unmark();
    }

    /** Where the result goes: the container in front of the Crafter, or the world. */
    interface Output {

        boolean hasRoom();

        /** How many results the output holds now. Throws when it cannot tell. */
        int count();

        /** Adds one result. May throw, before or after adding it. */
        void put();
    }

    enum Outcome {
        /** The grid is not 9 x 64 plain raw items. Nothing changed. */
        NOT_READY,
        /** The output has no room. Nothing changed. */
        OUTPUT_FULL,
        /** The craft could not start. Nothing changed. */
        NOT_STARTED,
        /** One result is in the output and the grid is empty. */
        CRAFTED,
        /** The result did not arrive; the grid holds its 576 again. */
        RESTORED,
        /** GameCore cannot tell whether the result arrived. Nothing was put back; the marker stays. */
        UNCONFIRMED
    }

    /**
     * @param markerLeft the Crafter still carries its pending marker
     * @param failure    what went wrong along the way, even on success; null if nothing did
     */
    record Result(Outcome outcome, boolean markerLeft, RuntimeException failure) {

        Result {
            Objects.requireNonNull(outcome, "outcome");
        }

        static Result of(Outcome outcome) {
            return new Result(outcome, false, null);
        }
    }

    static <S> Result run(CondensedRecipe recipe, Grid<S> grid, Output output) {
        Objects.requireNonNull(recipe, "recipe");
        Objects.requireNonNull(grid, "grid");
        Objects.requireNonNull(output, "output");
        if (!recipe.match(grid.slots()).matched()) {
            return Result.of(Outcome.NOT_READY);
        }
        int before;
        try {
            if (!output.hasRoom()) {
                return Result.of(Outcome.OUTPUT_FULL);
            }
            before = output.count();
        } catch (RuntimeException e) {
            return new Result(Outcome.NOT_STARTED, false, e);
        }

        S snapshot = grid.snapshot();
        try {
            if (!grid.clearAndMark(before)) {
                return Result.of(Outcome.NOT_STARTED);
            }
        } catch (RuntimeException e) {
            // A single update either happened or did not; the grid tells which.
            return stillFull(recipe, grid)
                    ? new Result(Outcome.NOT_STARTED, false, e)
                    : new Result(Outcome.UNCONFIRMED, true, e);
        }

        RuntimeException failure = null;
        try {
            output.put();
        } catch (RuntimeException e) {
            failure = e;
        }
        Integer after;
        try {
            after = output.count();
        } catch (RuntimeException e) {
            failure = chain(failure, e);
            after = null;
        }

        if (after != null && after == before + 1) {
            boolean unmarked;
            try {
                unmarked = grid.unmark();
            } catch (RuntimeException e) {
                failure = chain(failure, e);
                unmarked = false;
            }
            return new Result(Outcome.CRAFTED, !unmarked, failure);
        }
        if (after != null && after == before) {
            try {
                if (grid.restore(snapshot)) {
                    return new Result(Outcome.RESTORED, false, failure);
                }
            } catch (RuntimeException e) {
                failure = chain(failure, e);
            }
        }
        return new Result(Outcome.UNCONFIRMED, true, failure);
    }

    private static boolean stillFull(CondensedRecipe recipe, Grid<?> grid) {
        try {
            return recipe.match(grid.slots()).matched();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static RuntimeException chain(RuntimeException first, RuntimeException next) {
        if (first == null) {
            return next;
        }
        first.addSuppressed(next);
        return first;
    }
}
