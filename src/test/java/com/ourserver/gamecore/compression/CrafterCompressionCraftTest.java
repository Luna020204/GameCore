package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.compression.CrafterCompressionCraft.Outcome;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Crafter compression craft against every way the delivery can fail. Each test checks the
 * same rule: bone meal in the grid plus 576 for every Condensed Bone Meal in the output never goes
 * above 576 (no duplication), and stays exactly 576 whenever the outcome is known (no loss).
 */
class CrafterCompressionCraftTest {

    static final CondensedRecipe RECIPE = CondensedRecipe.CONDENSED_BONE_MEAL;
    static final MatrixSlot FULL = MatrixSlot.vanilla(Material.BONE_MEAL, 64);
    static final int INPUT = 576;

    /** A Crafter's grid and persistent marker. */
    static final class FakeGrid implements CrafterCompressionCraft.Grid<List<MatrixSlot>> {
        List<MatrixSlot> slots;
        String marker;
        boolean refuseClear;
        RuntimeException throwBeforeClear;
        RuntimeException throwAfterClear;
        RuntimeException throwOnRestore;
        boolean refuseUnmark;
        /** Something (a hopper, another plugin) puts items in the grid while the delivery runs. */
        boolean refilledDuringDelivery;
        int restores;

        FakeGrid(List<MatrixSlot> slots) {
            this.slots = new ArrayList<>(slots);
        }

        static FakeGrid full() {
            return new FakeGrid(Collections.nCopies(9, FULL));
        }

        @Override
        public List<MatrixSlot> slots() {
            return slots;
        }

        @Override
        public List<MatrixSlot> snapshot() {
            return new ArrayList<>(slots);
        }

        @Override
        public boolean clearAndMark(int outputBefore) {
            if (refuseClear) {
                return false;
            }
            if (throwBeforeClear != null) {
                throw throwBeforeClear;
            }
            slots = new ArrayList<>(Collections.nCopies(9, MatrixSlot.EMPTY));
            marker = "before=" + outputBefore;
            if (throwAfterClear != null) {
                throw throwAfterClear;
            }
            return true;
        }

        @Override
        public boolean restore(List<MatrixSlot> snapshot) {
            if (throwOnRestore != null) {
                throw throwOnRestore;
            }
            if (rawItems() != 0) {
                return false;
            }
            restores++;
            slots = new ArrayList<>(snapshot);
            marker = null;
            return true;
        }

        @Override
        public boolean unmark() {
            if (refuseUnmark) {
                return false;
            }
            marker = null;
            return true;
        }

        int rawItems() {
            return slots.stream().filter(slot -> slot.material() == Material.BONE_MEAL && !slot.custom())
                    .mapToInt(MatrixSlot::amount).sum();
        }
    }

    enum Delivery {
        /** Adds one. */
        NORMAL,
        /** Throws before adding anything. */
        THROW_BEFORE,
        /** Adds one, then throws: the partial success the craft must not undo. */
        ADD_THEN_THROW,
        /** Returns normally but nothing arrives (a plugin cancelled the item spawn, say). */
        LOST,
        /** Another plugin adds a second one while it runs. */
        ADD_TWO
    }

    /** A chest in front of the Crafter, holding some Condensed Bone Meal. */
    static final class FakeOutput implements CrafterCompressionCraft.Output {
        final FakeGrid grid;
        int count;
        int capacity = 27 * 64;
        Delivery delivery = Delivery.NORMAL;
        boolean countFailsAfterPut;
        boolean countFailsBefore;
        boolean hasRoomThrows;
        int puts;

        FakeOutput(FakeGrid grid) {
            this.grid = grid;
        }

        @Override
        public boolean hasRoom() {
            if (hasRoomThrows) {
                throw new IllegalStateException("chest gone");
            }
            return count < capacity;
        }

        @Override
        public int count() {
            if (puts == 0 && countFailsBefore) {
                throw new IllegalStateException("cannot read the chest");
            }
            if (puts > 0 && countFailsAfterPut) {
                throw new IllegalStateException("cannot read the chest");
            }
            return count;
        }

        @Override
        public void put() {
            puts++;
            if (grid.refilledDuringDelivery) {
                grid.slots.set(0, MatrixSlot.vanilla(Material.BONE_MEAL, 1));
            }
            switch (delivery) {
                case NORMAL -> count++;
                case THROW_BEFORE -> throw new IllegalStateException("inventory threw before adding");
                case ADD_THEN_THROW -> {
                    count++;
                    throw new IllegalStateException("inventory threw after adding");
                }
                case LOST -> {
                }
                case ADD_TWO -> count += 2;
            }
        }
    }

    private static int total(FakeGrid grid, FakeOutput output) {
        return grid.rawItems() + INPUT * output.count;
    }

    @Test
    void aFullGridMakesOneCondensedBoneMealAndEmptiesTheGrid() {
        FakeGrid grid = FakeGrid.full();
        FakeOutput output = new FakeOutput(grid);
        output.count = 3;

        CrafterCompressionCraft.Result result = CrafterCompressionCraft.run(RECIPE, grid, output);

        assertEquals(Outcome.CRAFTED, result.outcome());
        assertEquals(4, output.count);
        assertEquals(0, grid.rawItems());
        assertNull(grid.marker, "the marker is gone once the result is confirmed");
        assertFalse(result.markerLeft());
        assertNull(result.failure());
        assertEquals(INPUT + 3 * INPUT, total(grid, output));
    }

    @Test
    void anythingButNineStacksOf64UsesNothingUp() {
        List<List<MatrixSlot>> grids = List.of(
                withSlot(4, MatrixSlot.vanilla(Material.BONE_MEAL, 63)),
                withSlot(8, MatrixSlot.EMPTY),
                withSlot(0, new MatrixSlot(Material.BONE_MEAL, 64, true)),
                withSlot(3, MatrixSlot.vanilla(Material.BONE, 64)),
                Collections.nCopies(9, MatrixSlot.vanilla(Material.BONE_MEAL, 1)),
                Collections.nCopies(9, MatrixSlot.EMPTY));
        for (List<MatrixSlot> slots : grids) {
            FakeGrid grid = new FakeGrid(slots);
            FakeOutput output = new FakeOutput(grid);

            assertEquals(Outcome.NOT_READY, CrafterCompressionCraft.run(RECIPE, grid, output).outcome(), slots.toString());
            assertEquals(slots, grid.slots, "nothing used up");
            assertEquals(0, output.puts);
            assertNull(grid.marker);
        }
    }

    @Test
    void aFullOutputChestLeavesEverythingAsItWas() {
        FakeGrid grid = FakeGrid.full();
        FakeOutput output = new FakeOutput(grid);
        output.capacity = 5;
        output.count = 5;

        assertEquals(Outcome.OUTPUT_FULL, CrafterCompressionCraft.run(RECIPE, grid, output).outcome());
        assertEquals(INPUT, grid.rawItems());
        assertEquals(0, output.puts, "no bone block or anything else comes out");
        assertNull(grid.marker);

        output.capacity = 6; // a hopper under the chest took one out
        assertEquals(Outcome.CRAFTED, CrafterCompressionCraft.run(RECIPE, grid, output).outcome());
        assertEquals(6, output.count);
    }

    @Test
    void aDeliveryThatThrowsBeforeAddingPutsTheGridBack() {
        FakeGrid grid = FakeGrid.full();
        FakeOutput output = new FakeOutput(grid);
        output.delivery = Delivery.THROW_BEFORE;

        CrafterCompressionCraft.Result result = CrafterCompressionCraft.run(RECIPE, grid, output);

        assertEquals(Outcome.RESTORED, result.outcome());
        assertEquals(INPUT, grid.rawItems());
        assertEquals(0, output.count);
        assertNull(grid.marker);
        assertNotNull(result.failure());
    }

    @Test
    void aDeliveryThatAddsAndThenThrowsCountsAsCraftedAndIsNotDuplicated() {
        FakeGrid grid = FakeGrid.full();
        FakeOutput output = new FakeOutput(grid);
        output.count = 10;
        output.delivery = Delivery.ADD_THEN_THROW;

        CrafterCompressionCraft.Result result = CrafterCompressionCraft.run(RECIPE, grid, output);

        assertEquals(Outcome.CRAFTED, result.outcome());
        assertEquals(0, grid.restores, "the grid is never refilled after the result arrived");
        assertEquals(0, grid.rawItems());
        assertEquals(11, output.count);
        assertEquals(11 * INPUT, total(grid, output), "576 in, one condensed out: nothing extra");
        assertNotNull(result.failure(), "the exception is still reported");
        assertNull(grid.marker);
    }

    @Test
    void aResultThatSilentlyNeverArrivesPutsTheGridBack() {
        FakeGrid grid = FakeGrid.full();
        FakeOutput output = new FakeOutput(grid);
        output.delivery = Delivery.LOST;

        assertEquals(Outcome.RESTORED, CrafterCompressionCraft.run(RECIPE, grid, output).outcome());
        assertEquals(INPUT, total(grid, output));
        assertNull(grid.marker);
    }

    @Test
    void anOutputThatCannotBeReadAfterTheDeliveryIsNeitherRefilledNorUnmarked() {
        for (Delivery delivery : List.of(Delivery.NORMAL, Delivery.THROW_BEFORE, Delivery.ADD_THEN_THROW)) {
            FakeGrid grid = FakeGrid.full();
            FakeOutput output = new FakeOutput(grid);
            output.delivery = delivery;
            output.countFailsAfterPut = true;

            CrafterCompressionCraft.Result result = CrafterCompressionCraft.run(RECIPE, grid, output);

            assertEquals(Outcome.UNCONFIRMED, result.outcome(), delivery.name());
            assertEquals(0, grid.restores, "no refill without knowing: that could duplicate");
            assertEquals(0, grid.rawItems());
            assertTrue(total(grid, output) <= INPUT, "never more than went in");
            assertNotNull(grid.marker, "the marker stays for an admin");
            assertTrue(result.markerLeft());
            assertNotNull(result.failure());
        }
    }

    @Test
    void anOutputThatGainedTwoIsNotTrustedAndNothingIsPutBack() {
        FakeGrid grid = FakeGrid.full();
        FakeOutput output = new FakeOutput(grid);
        output.delivery = Delivery.ADD_TWO;

        CrafterCompressionCraft.Result result = CrafterCompressionCraft.run(RECIPE, grid, output);

        assertEquals(Outcome.UNCONFIRMED, result.outcome());
        assertEquals(0, grid.restores);
        assertNotNull(grid.marker);
    }

    @Test
    void aGridThatWasRefilledDuringAFailedDeliveryIsNotOverwritten() {
        FakeGrid grid = FakeGrid.full();
        grid.refilledDuringDelivery = true;
        FakeOutput output = new FakeOutput(grid);
        output.delivery = Delivery.THROW_BEFORE;

        CrafterCompressionCraft.Result result = CrafterCompressionCraft.run(RECIPE, grid, output);

        assertEquals(Outcome.UNCONFIRMED, result.outcome());
        assertEquals(1, grid.rawItems(), "the new item stays; the 576 are not written over it");
        assertNotNull(grid.marker);
    }

    @Test
    void aRestoreThatThrowsLeavesTheMarker() {
        FakeGrid grid = FakeGrid.full();
        grid.throwOnRestore = new IllegalStateException("block changed");
        FakeOutput output = new FakeOutput(grid);
        output.delivery = Delivery.THROW_BEFORE;

        CrafterCompressionCraft.Result result = CrafterCompressionCraft.run(RECIPE, grid, output);

        assertEquals(Outcome.UNCONFIRMED, result.outcome());
        assertNotNull(grid.marker);
        assertEquals(1, result.failure().getSuppressed().length, "both failures are kept");
    }

    @Test
    void failuresBeforeTheGridIsEmptiedChangeNothing() {
        FakeGrid refused = FakeGrid.full();
        refused.refuseClear = true;
        FakeOutput refusedOutput = new FakeOutput(refused);
        assertEquals(Outcome.NOT_STARTED, CrafterCompressionCraft.run(RECIPE, refused, refusedOutput).outcome());
        assertEquals(INPUT, refused.rawItems());
        assertEquals(0, refusedOutput.puts);

        FakeGrid unreadable = FakeGrid.full();
        FakeOutput unreadableOutput = new FakeOutput(unreadable);
        unreadableOutput.countFailsBefore = true;
        assertEquals(Outcome.NOT_STARTED, CrafterCompressionCraft.run(RECIPE, unreadable, unreadableOutput).outcome());
        assertEquals(INPUT, unreadable.rawItems());
        assertNull(unreadable.marker);

        FakeGrid gone = FakeGrid.full();
        FakeOutput goneOutput = new FakeOutput(gone);
        goneOutput.hasRoomThrows = true;
        assertEquals(Outcome.NOT_STARTED, CrafterCompressionCraft.run(RECIPE, gone, goneOutput).outcome());
        assertEquals(INPUT, gone.rawItems());

        FakeGrid threw = FakeGrid.full();
        threw.throwBeforeClear = new IllegalStateException("update threw");
        FakeOutput threwOutput = new FakeOutput(threw);
        CrafterCompressionCraft.Result result = CrafterCompressionCraft.run(RECIPE, threw, threwOutput);
        assertEquals(Outcome.NOT_STARTED, result.outcome(), "the grid is still full, so nothing happened");
        assertEquals(0, threwOutput.puts);
        assertNotNull(result.failure());
    }

    @Test
    void anEmptyingThatThrowsAfterItHappenedIsNotDelivered() {
        FakeGrid grid = FakeGrid.full();
        grid.throwAfterClear = new IllegalStateException("update threw late");
        FakeOutput output = new FakeOutput(grid);

        CrafterCompressionCraft.Result result = CrafterCompressionCraft.run(RECIPE, grid, output);

        assertEquals(Outcome.UNCONFIRMED, result.outcome());
        assertEquals(0, output.puts, "no result for an emptying it cannot confirm");
        assertTrue(total(grid, output) <= INPUT);
        assertNotNull(grid.marker);
    }

    @Test
    void aMarkerThatCannotBeRemovedAfterASuccessIsReported() {
        FakeGrid grid = FakeGrid.full();
        grid.refuseUnmark = true;
        FakeOutput output = new FakeOutput(grid);

        CrafterCompressionCraft.Result result = CrafterCompressionCraft.run(RECIPE, grid, output);

        assertEquals(Outcome.CRAFTED, result.outcome());
        assertTrue(result.markerLeft());
        assertEquals(INPUT, total(grid, output));
    }

    private static List<MatrixSlot> withSlot(int index, MatrixSlot slot) {
        List<MatrixSlot> slots = new ArrayList<>(Collections.nCopies(9, FULL));
        slots.set(index, slot);
        return slots;
    }
}
