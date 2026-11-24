package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.compression.CrafterCompressionCraft.Outcome;
import com.ourserver.gamecore.compression.CrafterCompressionCraftTest.FakeGrid;
import org.bukkit.entity.Item;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The real output code of {@link CrafterBlocks} (container counting and item drops) under the
 * real {@link CrafterCompressionCraft}: only the slots and the spawned entity are fakes.
 */
class CrafterOutputTest {

    /** A container slot: a Condensed Bone Meal stack, or something else. */
    record Stack(boolean condensed, int amount) {
    }

    /** A 27-slot chest. */
    static final class Chest {
        final Stack[] slots = new Stack[27];

        Stack[] contents() {
            return slots.clone();
        }

        /** Like Inventory#addItem: tops up a condensed stack first, else the first empty slot. */
        void addOne() {
            for (int i = 0; i < slots.length; i++) {
                if (slots[i] != null && slots[i].condensed() && slots[i].amount() < 64) {
                    slots[i] = new Stack(true, slots[i].amount() + 1);
                    return;
                }
            }
            for (int i = 0; i < slots.length; i++) {
                if (slots[i] == null) {
                    slots[i] = new Stack(true, 1);
                    return;
                }
            }
        }

        boolean hasRoom() {
            return Arrays.stream(slots).anyMatch(slot -> slot == null || (slot.condensed() && slot.amount() < 64));
        }

        int condensed() {
            return Arrays.stream(slots).filter(slot -> slot != null && slot.condensed()).mapToInt(Stack::amount).sum();
        }
    }

    private static CrafterCompressionCraft.Output output(Chest chest, Runnable add) {
        return CrafterBlocks.store(chest::contents, Stack::condensed, Stack::amount, chest::hasRoom, add);
    }

    @Test
    void theResultGoesIntoTheChestAndOnlyResultsAreCounted() {
        Chest chest = new Chest();
        chest.slots[0] = new Stack(false, 64); // bone blocks, say
        chest.slots[3] = new Stack(true, 5);
        FakeGrid grid = FakeGrid.full();

        assertEquals(Outcome.CRAFTED, CrafterCompressionCraft.run(CondensedRecipe.CONDENSED_BONE_MEAL, grid,
                output(chest, chest::addOne)).outcome());
        assertEquals(6, chest.condensed());
        assertEquals(0, grid.rawItems());
    }

    @Test
    void anInsertThatLandsThenThrowsIsCraftedNotDuplicated() {
        for (boolean intoExistingStack : new boolean[] {true, false}) {
            Chest chest = new Chest();
            if (intoExistingStack) {
                chest.slots[10] = new Stack(true, 20);
            }
            int before = chest.condensed();
            FakeGrid grid = FakeGrid.full();

            CrafterCompressionCraft.Result result = CrafterCompressionCraft.run(CondensedRecipe.CONDENSED_BONE_MEAL, grid,
                    output(chest, () -> {
                        chest.addOne();
                        throw new IllegalStateException("addItem threw after placing the item");
                    }));

            assertEquals(Outcome.CRAFTED, result.outcome());
            assertEquals(before + 1, chest.condensed());
            assertEquals(0, grid.rawItems(), "the 576 are not handed back on top of the result");
            assertEquals(0, grid.restores);
            assertNull(grid.marker);
            assertNotNull(result.failure());
        }
    }

    @Test
    void anInsertThatThrowsFirstGivesTheBoneMealBack() {
        Chest chest = new Chest();
        FakeGrid grid = FakeGrid.full();

        CrafterCompressionCraft.Result result = CrafterCompressionCraft.run(CondensedRecipe.CONDENSED_BONE_MEAL, grid,
                output(chest, () -> {
                    throw new IllegalStateException("addItem threw before placing anything");
                }));

        assertEquals(Outcome.RESTORED, result.outcome());
        assertEquals(0, chest.condensed());
        assertEquals(576, grid.rawItems());
        assertNull(grid.marker);
    }

    @Test
    void aFullChestIsNeverAddedTo() {
        Chest chest = new Chest();
        Arrays.fill(chest.slots, new Stack(false, 64));
        FakeGrid grid = FakeGrid.full();
        int[] adds = {0};

        assertEquals(Outcome.OUTPUT_FULL, CrafterCompressionCraft.run(CondensedRecipe.CONDENSED_BONE_MEAL, grid,
                output(chest, () -> adds[0]++)).outcome());
        assertEquals(0, adds[0]);
        assertEquals(576, grid.rawItems());

        chest.slots[26] = new Stack(true, 63); // one condensed stack with room left
        assertEquals(Outcome.CRAFTED, CrafterCompressionCraft.run(CondensedRecipe.CONDENSED_BONE_MEAL, grid,
                output(chest, chest::addOne)).outcome());
        assertEquals(64, chest.condensed());
    }

    // --- dropping

    private static Item item(boolean valid) {
        return (Item) Proxy.newProxyInstance(Item.class.getClassLoader(), new Class<?>[] {Item.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isValid" -> valid;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "Item";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static CrafterCompressionCraft.Result dropWith(FakeGrid grid, Supplier<Item> spawn) {
        return CrafterCompressionCraft.run(CondensedRecipe.CONDENSED_BONE_MEAL, grid, CrafterBlocks.drop(spawn));
    }

    @Test
    void aDroppedResultInTheWorldIsCrafted() {
        int[] spawned = {0};
        FakeGrid grid = FakeGrid.full();

        CrafterCompressionCraft.Result result = dropWith(grid, () -> {
            spawned[0]++;
            return item(true);
        });

        assertEquals(Outcome.CRAFTED, result.outcome());
        assertEquals(1, spawned[0], "exactly one item entity");
        assertEquals(0, grid.rawItems());
        assertNull(grid.marker);
    }

    @Test
    void aDropAnotherPluginCancelledGivesTheBoneMealBack() {
        FakeGrid grid = FakeGrid.full();

        assertEquals(Outcome.RESTORED, dropWith(grid, () -> item(false)).outcome(), "ItemSpawnEvent cancelled");
        assertEquals(576, grid.rawItems());
        assertNull(grid.marker);
    }

    @Test
    void aDropThatThrowsIsNeitherRetriedNorHandedBack() {
        int[] spawned = {0};
        FakeGrid grid = FakeGrid.full();

        CrafterCompressionCraft.Result result = dropWith(grid, () -> {
            spawned[0]++;
            throw new IllegalStateException("threw after the entity may have been added");
        });

        assertEquals(Outcome.UNCONFIRMED, result.outcome());
        assertEquals(1, spawned[0], "not dropped a second time");
        assertEquals(0, grid.rawItems(), "not refilled: the item may be lying in the world");
        assertNotNull(grid.marker, "left for an admin");
        assertTrue(result.markerLeft());
    }

    @Test
    void aDropOutputDropsOnce() {
        CrafterCompressionCraft.Output output = CrafterBlocks.drop(() -> item(true));
        assertEquals(0, output.count());
        output.put();
        assertEquals(1, output.count());
        assertThrows(IllegalStateException.class, output::put);
    }
}
