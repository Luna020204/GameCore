package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.compression.CondensedCraft.Outcome;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CondensedCraftTest {

    private static final CondensedRecipe RECIPE = CondensedRecipe.CONDENSED_BONE_MEAL;
    private static final MatrixSlot FULL = MatrixSlot.vanilla(Material.BONE_MEAL, 64);

    /** A grid kept as a list, counting how often each step ran. */
    private static final class FakeGrid implements CondensedCraft.Grid<List<MatrixSlot>> {
        List<MatrixSlot> slots;
        int clears;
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
        public void clear() {
            clears++;
            slots = new ArrayList<>(Collections.nCopies(9, MatrixSlot.EMPTY));
        }

        @Override
        public void restore(List<MatrixSlot> snapshot) {
            restores++;
            slots = new ArrayList<>(snapshot);
        }

        int rawItems() {
            return slots.stream().mapToInt(MatrixSlot::amount).sum();
        }
    }

    /** Counts results handed over; can be told it has no room or that handing over fails. */
    private static final class FakeDelivery implements CondensedCraft.Delivery {
        boolean room = true;
        boolean fails;
        RuntimeException throwing;
        int delivered;

        @Override
        public boolean hasRoom() {
            return room;
        }

        @Override
        public boolean deliver() {
            if (throwing != null) {
                throw throwing;
            }
            if (fails) {
                return false;
            }
            delivered++;
            return true;
        }
    }

    @Test
    void aMatchingGridIsEmptiedAndOneResultHandedOver() {
        FakeGrid grid = FakeGrid.full();
        FakeDelivery delivery = new FakeDelivery();

        assertEquals(Outcome.CRAFTED, CondensedCraft.run(RECIPE, grid, delivery));
        assertEquals(0, grid.rawItems(), "all 576 raw items are used");
        assertEquals(1, delivery.delivered);
        assertEquals(0, grid.restores);
    }

    @Test
    void aSecondCraftOnTheSameGridDoesNothing() {
        // Two clicks in the same tick: both are scheduled, the second finds the grid empty.
        FakeGrid grid = FakeGrid.full();
        FakeDelivery delivery = new FakeDelivery();

        CondensedCraft.run(RECIPE, grid, delivery);

        assertEquals(Outcome.GRID_CHANGED, CondensedCraft.run(RECIPE, grid, delivery));
        assertEquals(1, delivery.delivered, "no second result");
        assertEquals(1, grid.clears);
    }

    @Test
    void aGridChangedBeforeTheNextTickIsLeftAlone() {
        FakeGrid grid = FakeGrid.full();
        grid.slots.set(0, MatrixSlot.vanilla(Material.BONE_MEAL, 63));
        FakeDelivery delivery = new FakeDelivery();

        assertEquals(Outcome.GRID_CHANGED, CondensedCraft.run(RECIPE, grid, delivery));
        assertEquals(575, grid.rawItems());
        assertEquals(0, grid.clears);
        assertEquals(0, delivery.delivered);
    }

    @Test
    void noRoomTakesNothing() {
        FakeGrid grid = FakeGrid.full();
        FakeDelivery delivery = new FakeDelivery();
        delivery.room = false;

        assertEquals(Outcome.NO_ROOM, CondensedCraft.run(RECIPE, grid, delivery));
        assertEquals(576, grid.rawItems());
        assertEquals(0, grid.clears);
        assertEquals(0, delivery.delivered);
    }

    @Test
    void aFailedHandOverPutsTheGridBack() {
        FakeGrid grid = FakeGrid.full();
        List<MatrixSlot> before = grid.snapshot();
        FakeDelivery delivery = new FakeDelivery();
        delivery.fails = true;

        assertEquals(Outcome.DELIVERY_FAILED, CondensedCraft.run(RECIPE, grid, delivery));
        assertEquals(before, grid.slots);
        assertEquals(1, grid.restores);
        assertEquals(0, delivery.delivered);
    }

    @Test
    void aThrowingHandOverPutsTheGridBackAndRethrows() {
        FakeGrid grid = FakeGrid.full();
        FakeDelivery delivery = new FakeDelivery();
        delivery.throwing = new IllegalStateException("boom");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> CondensedCraft.run(RECIPE, grid, delivery));

        assertSame(delivery.throwing, thrown);
        assertEquals(576, grid.rawItems());
        assertEquals(1, grid.restores);
    }

    @Test
    void anEmptyCursorHasRoom() {
        assertTrue(CondensedCraft.cursorHasRoom(true, false, 0, 64));
    }

    @Test
    void theSameItemBelowAFullStackHasRoom() {
        assertTrue(CondensedCraft.cursorHasRoom(false, true, 63, 64));
    }

    @Test
    void aFullStackOfTheSameItemHasNoRoom() {
        assertFalse(CondensedCraft.cursorHasRoom(false, true, 64, 64));
    }

    @Test
    void anotherItemOnTheCursorHasNoRoom() {
        assertFalse(CondensedCraft.cursorHasRoom(false, false, 1, 64));
    }

    @Test
    void nullArgumentsAreRejected() {
        FakeGrid grid = FakeGrid.full();
        FakeDelivery delivery = new FakeDelivery();

        assertThrows(NullPointerException.class, () -> CondensedCraft.run(null, grid, delivery));
        assertThrows(NullPointerException.class, () -> CondensedCraft.run(RECIPE, null, delivery));
        assertThrows(NullPointerException.class, () -> CondensedCraft.run(RECIPE, grid, null));
    }
}
