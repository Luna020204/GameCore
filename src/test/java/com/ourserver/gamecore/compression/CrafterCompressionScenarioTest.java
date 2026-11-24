package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.compression.CrafterCompressionCraftTest.FakeGrid;
import com.ourserver.gamecore.compression.CrafterCompressionCraftTest.FakeOutput;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Redstone pulses, hoppers, chunk unloads and restarts, run through the same pieces the listener
 * uses: {@link CrafterCompression#decide}, {@link CrafterCraftQueue} for HIGH, MONITOR and the next
 * tick, and {@link CrafterCompressionCraft}. Only the Paper calls around them are simulated here;
 * the real server is checked by hand (docs/crafter-compression.md).
 */
class CrafterCompressionScenarioTest {

    private static final CondensedRecipe RECIPE = CondensedRecipe.CONDENSED_BONE_MEAL;
    private static final UUID WORLD = UUID.randomUUID();
    private static final UUID CLAIM = UUID.randomUUID();
    private static final CrafterCraftQueue.Position AT = new CrafterCraftQueue.Position(WORLD, 100, 64, -40);

    /** One Crafter in a claim, a chest in front of it, and the server's tick loop. */
    private static final class Server {
        CrafterCraftQueue queue = new CrafterCraftQueue();
        final FakeGrid grid = new FakeGrid(Collections.nCopies(9, MatrixSlot.EMPTY));
        final FakeOutput chest = new FakeOutput(grid);
        boolean modeStored = true;
        Optional<UUID> boundClaim = Optional.of(CLAIM);
        Optional<UUID> claimHere = Optional.of(CLAIM);
        boolean chunkLoaded = true;
        /** Another plugin at HIGHEST that uncancels every Crafter craft. */
        boolean uncancelledByAnotherPlugin;
        final List<CrafterCraftQueue.Position> tasks = new ArrayList<>();
        int boneBlocks;
        int cancelled;

        CrafterCompression.Decision decide() {
            return CrafterCompression.decide(modeStored, CrafterCompression.claimApplies(boundClaim, claimHere),
                    grid.marker != null, RECIPE.match(grid.slots));
        }

        /** A redstone pulse: the Crafter fires CrafterCraftEvent when its grid is a vanilla recipe. */
        void pulse() {
            if (!vanillaRecipe()) {
                return; // vanilla finds no recipe: no event at all
            }
            boolean eventCancelled = queue.onHigh(AT, decide());
            if (uncancelledByAnotherPlugin) {
                eventCancelled = false;
            }
            if (queue.onMonitor(AT, eventCancelled)) {
                tasks.add(AT);
            }
            if (eventCancelled) {
                cancelled++;
            } else {
                // Vanilla: one bone block out, one bone meal from each slot.
                boneBlocks++;
                for (int i = 0; i < 9; i++) {
                    MatrixSlot slot = grid.slots.get(i);
                    grid.slots.set(i, slot.amount() == 1 ? MatrixSlot.EMPTY : MatrixSlot.vanilla(slot.material(), slot.amount() - 1));
                }
            }
        }

        /** The next tick: what the listener's task does. */
        void tick() {
            List<CrafterCraftQueue.Position> due = new ArrayList<>(tasks);
            tasks.clear();
            for (CrafterCraftQueue.Position position : due) {
                if (!queue.take(position) || !chunkLoaded || decide() != CrafterCompression.Decision.COMPRESS) {
                    continue;
                }
                CrafterCompressionCraft.run(RECIPE, grid, chest);
            }
        }

        void unloadChunk() {
            chunkLoaded = false;
            queue.dropChunk(WORLD, AT.x() >> 4, AT.z() >> 4);
        }

        /** A restart: memory is gone, the block (grid, mode, marker) and the chest are saved. */
        void restart() {
            queue = new CrafterCraftQueue();
            tasks.clear();
            chunkLoaded = true;
        }

        /** A hopper above: one bone meal into the slot with the fewest, like CrafterBlockEntity#canPlaceItem. */
        boolean hopperInsertsOne() {
            int target = -1;
            for (int i = 0; i < 9; i++) {
                int amount = grid.slots.get(i).amount();
                if (amount < 64 && (target < 0 || amount < grid.slots.get(target).amount())) {
                    target = i;
                }
            }
            if (target < 0) {
                return false;
            }
            grid.slots.set(target, MatrixSlot.vanilla(Material.BONE_MEAL, grid.slots.get(target).amount() + 1));
            return true;
        }

        void fill() {
            for (int i = 0; i < 9; i++) {
                grid.slots.set(i, MatrixSlot.vanilla(Material.BONE_MEAL, 64));
            }
        }

        private boolean vanillaRecipe() {
            return grid.slots.stream().allMatch(slot -> slot.material() == Material.BONE_MEAL && slot.amount() > 0);
        }

        int total() {
            return grid.rawItems() + 576 * chest.count;
        }
    }

    @Test
    void aCrafterWithoutTheModeCraftsBoneBlocksTheVanillaWay() {
        Server server = new Server();
        server.modeStored = false;
        server.fill();

        server.pulse();
        server.tick();

        assertEquals(1, server.boneBlocks);
        assertEquals(576 - 9, server.grid.rawItems(), "vanilla uses one from each slot");
        assertEquals(0, server.chest.count);
        assertTrue(server.tasks.isEmpty());
    }

    @Test
    void aHopperFillingTheGridWithAPulseAfterEveryItemUsesNothingUpUntil576() {
        Server server = new Server();
        int inserted = 0;
        while (inserted < 576) {
            assertTrue(server.hopperInsertsOne());
            inserted++;
            server.pulse();
            server.tick();
            if (inserted < 576) {
                assertEquals(inserted, server.grid.rawItems(), "after " + inserted + " items");
                assertEquals(0, server.chest.count);
            }
        }
        assertEquals(0, server.boneBlocks, "never a bone block");
        assertEquals(1, server.chest.count, "the last item completed the 576 and that pulse crafted");
        assertEquals(0, server.grid.rawItems());

        // The hopper keeps going: the next 576 make the next one.
        for (int i = 0; i < 576; i++) {
            assertTrue(server.hopperInsertsOne());
            server.pulse();
            server.tick();
        }
        assertEquals(2, server.chest.count);
        assertEquals(1152, server.total());
    }

    @Test
    void manyPulsesBeforeTheNextTickCraftOnce() {
        Server server = new Server();
        server.fill();

        for (int i = 0; i < 20; i++) {
            server.pulse();
        }
        assertEquals(1, server.tasks.size(), "one task, however many pulses");
        assertEquals(1, server.queue.size());
        server.tick();

        assertEquals(1, server.chest.count);
        assertEquals(576, server.total());
        assertEquals(0, server.queue.size());

        // Pulses on an empty grid fire no event; a refilled grid crafts again.
        server.pulse();
        server.tick();
        assertEquals(1, server.chest.count);
        server.fill();
        server.pulse();
        server.pulse();
        server.tick();
        assertEquals(2, server.chest.count);
        assertEquals(1152, server.total());
    }

    @Test
    void aFullChestStopsTheCraftAndKeepsTheBoneMeal() {
        Server server = new Server();
        server.chest.capacity = 1;
        server.chest.count = 1;
        server.fill();

        for (int i = 0; i < 5; i++) {
            server.pulse();
            server.tick();
        }

        assertEquals(576, server.grid.rawItems(), "nothing used up while the chest is full");
        assertEquals(1, server.chest.count);
        assertEquals(0, server.boneBlocks);
        assertEquals(5, server.cancelled);

        server.chest.capacity = 2;
        server.pulse();
        server.tick();
        assertEquals(2, server.chest.count);
        assertEquals(0, server.grid.rawItems());
    }

    @Test
    void aChunkUnloadBeforeTheTaskDropsTheCraftAndKeepsTheGrid() {
        Server server = new Server();
        server.fill();
        server.pulse();

        server.unloadChunk();
        server.tick();

        assertEquals(576, server.grid.rawItems());
        assertEquals(0, server.chest.count);
        assertEquals(0, server.queue.size());

        server.chunkLoaded = true;
        server.pulse();
        server.tick();
        assertEquals(1, server.chest.count, "the next pulse after the reload crafts");
        assertEquals(576, server.total());
    }

    @Test
    void aRestartBeforeTheTaskKeepsTheGridAndTheMode() {
        Server server = new Server();
        server.fill();
        server.pulse();

        server.restart();
        server.tick();
        assertEquals(576, server.grid.rawItems(), "the queued craft died with the server, the items did not");

        server.pulse();
        server.tick();
        assertEquals(1, server.chest.count, "the stored mode still applies after the restart");
        assertEquals(576, server.total());
    }

    @Test
    void aCrashDuringTheCraftLeavesAMarkerThatStopsTheCrafter() {
        Server server = new Server();
        server.fill();
        server.chest.countFailsAfterPut = true; // the craft cannot be confirmed
        server.pulse();
        server.tick();
        assertTrue(server.grid.marker != null);
        assertTrue(server.total() <= 576);

        // After a restart the marker is still in the saved block: no more crafts until it is cleared.
        server.restart();
        server.chest.countFailsAfterPut = false;
        server.fill();
        server.pulse();
        server.tick();
        assertEquals(576, server.grid.rawItems(), "waits for an admin");
        assertEquals(0, server.boneBlocks);
    }

    @Test
    void anUnconfirmedCraftIsNeverRetriedUntilAnAdminResolvesIt() {
        Server server = new Server();
        server.fill();
        server.chest.countFailsAfterPut = true;
        server.pulse();
        server.tick();
        String marker = server.grid.marker;
        assertTrue(marker != null);
        int putsAfterFailure = server.chest.puts;

        // The output can be read again and a hopper refills the grid; a redstone clock keeps pulsing.
        server.chest.countFailsAfterPut = false;
        server.fill();
        for (int i = 0; i < 50; i++) {
            server.pulse();
            server.tick();
        }
        assertEquals(putsAfterFailure, server.chest.puts, "no automatic retry, no second delivery");
        assertEquals(marker, server.grid.marker, "the marker is untouched");
        assertEquals(576, server.grid.rawItems());
        assertEquals(0, server.boneBlocks);
        assertTrue(server.tasks.isEmpty());

        // The admin checked the chest and resolved it: the Crafter compresses again.
        server.grid.marker = null;
        server.pulse();
        server.tick();
        assertEquals(putsAfterFailure + 1, server.chest.puts);
        assertEquals(0, server.grid.rawItems());
    }

    @Test
    void whenAnotherPluginUncancelsTheCraftGameCoreDoesNotCraftToo() {
        Server server = new Server();
        server.uncancelledByAnotherPlugin = true;
        server.fill();

        server.pulse();
        server.tick();

        assertEquals(0, server.chest.count, "MONITOR saw it uncancelled, so nothing was queued");
        assertTrue(server.tasks.isEmpty());
        assertEquals(1, server.boneBlocks, "that plugin got the vanilla craft it asked for");
    }

    @Test
    void theNextTickChecksEverythingAgain() {
        Server modeOff = new Server();
        modeOff.fill();
        modeOff.pulse();
        modeOff.modeStored = false;
        modeOff.tick();
        assertEquals(576, modeOff.grid.rawItems(), "mode turned off meanwhile");

        Server claimGone = new Server();
        claimGone.fill();
        claimGone.pulse();
        claimGone.claimHere = Optional.empty();
        claimGone.tick();
        assertEquals(576, claimGone.grid.rawItems(), "claim expired meanwhile");

        Server otherClaim = new Server();
        otherClaim.fill();
        otherClaim.claimHere = Optional.of(UUID.randomUUID());
        otherClaim.pulse();
        otherClaim.tick();
        assertEquals(576, otherClaim.grid.rawItems(), "a new claim over it does not inherit the mode");
        assertEquals(0, otherClaim.boneBlocks, "but it keeps waiting, not crafting the vanilla way");

        Server taken = new Server();
        taken.fill();
        taken.pulse();
        taken.grid.slots.set(2, MatrixSlot.vanilla(Material.BONE_MEAL, 63)); // a player took one
        taken.tick();
        assertEquals(575, taken.grid.rawItems());
        assertEquals(0, taken.chest.count);
    }

    @Test
    void aBrokenOrDisabledServerDropsTheQueue() {
        CrafterCraftQueue queue = new CrafterCraftQueue();
        assertTrue(queue.onHigh(AT, CrafterCompression.Decision.COMPRESS));
        assertTrue(queue.onMonitor(AT, true));
        queue.clear();
        assertFalse(queue.take(AT), "a task after the plugin stopped does nothing");
    }
}
