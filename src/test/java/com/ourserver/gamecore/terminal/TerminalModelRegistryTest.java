package com.ourserver.gamecore.terminal;

import org.bukkit.block.BlockFace;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * One body and one neon display per terminal: never two, none left behind, back after it is lost, and a
 * screen that follows the terminal without new entities.
 */
class TerminalModelRegistryTest {

    private static final UUID WORLD = UUID.randomUUID();
    private static final TerminalModelRegistry.Pos A = new TerminalModelRegistry.Pos(WORLD, 3, 64, 5);
    private static final TerminalModelRegistry.Pos B = new TerminalModelRegistry.Pos(WORLD, 40, 64, 5);
    private static final TerminalModelRegistry.Pos NEXT_TO_A = new TerminalModelRegistry.Pos(WORLD, 4, 64, 5);

    private static final TerminalNeon.Status EMPTY = new TerminalNeon.Status(TerminalNeon.Stock.EMPTY, true, false);
    private static final TerminalNeon.Status SELLABLE = new TerminalNeon.Status(TerminalNeon.Stock.SELLABLE, true, false);
    private static final TerminalNeon.Status UNSELLABLE = new TerminalNeon.Status(TerminalNeon.Stock.UNSELLABLE, true, false);

    /** The displays the fake world made for one terminal. */
    private static final class FakeModel implements TerminalModelRegistry.Model {
        final TerminalModelRegistry.Pos pos;
        final BlockFace front;
        TerminalModel.Light light;
        final List<TerminalNeon.Display> screens = new ArrayList<>();
        boolean valid = true;
        boolean removed;

        FakeModel(TerminalModelRegistry.Pos pos, BlockFace front, TerminalModel.Light light, TerminalNeon.Display neon) {
            this.pos = pos;
            this.front = front;
            this.light = light;
            screens.add(neon);
        }

        TerminalNeon.Display screen() {
            return screens.getLast();
        }

        @Override
        public boolean isValid() {
            return valid && !removed;
        }

        @Override
        public void light(TerminalModel.Light next) {
            light = next;
        }

        @Override
        public void neon(TerminalNeon.Display display) {
            screens.add(display);
        }

        @Override
        public void remove() {
            removed = true;
        }
    }

    /** A scheduler the test drives tick by tick. */
    private final class FakeTimer implements TerminalModelRegistry.Timer {
        final List<long[]> due = new ArrayList<>();
        final List<Runnable> tasks = new ArrayList<>();
        final Set<Integer> cancelled = new HashSet<>();
        long now;

        @Override
        public Runnable after(long ticks, Runnable task) {
            int id = tasks.size();
            tasks.add(task);
            due.add(new long[] {now + ticks, id});
            return () -> cancelled.add(id);
        }

        void advance(long ticks) {
            long until = now + ticks;
            while (true) {
                long[] next = null;
                for (long[] entry : due) {
                    if (entry[0] <= until && (next == null || entry[0] < next[0])) {
                        next = entry;
                    }
                }
                if (next == null) {
                    break;
                }
                due.remove(next);
                now = next[0];
                if (!cancelled.contains((int) next[1])) {
                    tasks.get((int) next[1]).run();
                }
            }
            now = until;
        }

        long pending() {
            return due.stream().filter(entry -> !cancelled.contains((int) entry[1])).count();
        }
    }

    private final Set<TerminalModelRegistry.Pos> terminals = new HashSet<>(Set.of(A, B));
    private final Set<String> loadedChunks = new HashSet<>(Set.of("0,0", "2,0"));
    private final Map<TerminalModelRegistry.Pos, BlockFace> fronts = new HashMap<>();
    private final Map<TerminalModelRegistry.Pos, TerminalNeon.Status> statuses = new HashMap<>();
    private TerminalModel.Light light = new TerminalModel.Light(0, 15);
    private final List<FakeModel> spawned = new ArrayList<>();
    private final FakeTimer timer = new FakeTimer();
    private int statusReads;

    private final TerminalModelRegistry registry = new TerminalModelRegistry(new TerminalModelRegistry.Site() {
        @Override
        public boolean isLoaded(TerminalModelRegistry.Pos pos) {
            return loadedChunks.contains(pos.chunkX() + "," + pos.chunkZ());
        }

        @Override
        public boolean isTerminal(TerminalModelRegistry.Pos pos) {
            return terminals.contains(pos);
        }

        @Override
        public BlockFace front(TerminalModelRegistry.Pos pos) {
            return fronts.getOrDefault(pos, BlockFace.SOUTH);
        }

        @Override
        public TerminalModel.Light light(TerminalModelRegistry.Pos pos, BlockFace front) {
            return light;
        }

        @Override
        public TerminalNeon.Status status(TerminalModelRegistry.Pos pos) {
            statusReads++;
            return statuses.getOrDefault(pos, EMPTY);
        }

        @Override
        public TerminalModelRegistry.Model spawn(TerminalModelRegistry.Pos pos, BlockFace front, TerminalModel.Light l,
                                                 TerminalNeon.Display neon) {
            FakeModel model = new FakeModel(pos, front, l, neon);
            spawned.add(model);
            return model;
        }
    }, timer);

    private long live() {
        return spawned.stream().filter(FakeModel::isValid).count();
    }

    private FakeModel modelOf(TerminalModelRegistry.Pos pos) {
        for (int i = spawned.size() - 1; i >= 0; i--) {
            if (spawned.get(i).pos.equals(pos)) {
                return spawned.get(i);
            }
        }
        throw new AssertionError("no model at " + pos);
    }

    // --- one model per terminal ---

    @Test
    void aTerminalGetsOneModelHoweverOftenItIsShown() {
        assertTrue(registry.show(A));
        assertFalse(registry.show(A), "placing, a chunk load and a check all asking again");
        registry.showAll(List.of(A, A, B));

        assertEquals(2, spawned.size());
        assertEquals(2, live());
    }

    @Test
    void somethingThatIsNotATerminalGetsNoModel() {
        assertFalse(registry.show(NEXT_TO_A));
        assertTrue(spawned.isEmpty());
    }

    @Test
    void breakingATerminalRemovesItsModelAndItsTimer() {
        statuses.put(A, SELLABLE);
        registry.show(A);
        registry.sold(A);
        terminals.remove(A);

        registry.hide(A);

        assertTrue(modelOf(A).removed);
        assertFalse(registry.isShown(A));
        assertEquals(0, timer.pending(), "the SOLD! timer goes with it");
    }

    @Test
    void aTerminalRemovedWithoutAnEventLosesItsModelOnTheNextCheck() {
        registry.show(A);
        terminals.remove(A);

        registry.validate();

        assertEquals(0, live());
        assertEquals(0, registry.size());
    }

    @Test
    void aLostDisplayIsMadeAgainOnTheNextCheck() {
        registry.show(A);
        modelOf(A).valid = false;

        registry.validate();

        assertEquals(2, spawned.size());
        assertEquals(1, live());
    }

    @Test
    void unloadingAChunkRemovesItsModelsAndLoadingItShowsThemOnceWithTheirCurrentScreen() {
        statuses.put(A, SELLABLE);
        registry.showAll(List.of(A, B));
        registry.sold(A);
        loadedChunks.remove("0,0");

        registry.chunkUnloaded(WORLD, 0, 0);
        assertTrue(spawned.getFirst().removed, "nothing stays behind in an unloaded chunk");
        assertTrue(registry.isShown(B), "another chunk is not touched");
        assertEquals(0, timer.pending(), "no timer runs for an unloaded terminal");

        statuses.put(A, UNSELLABLE);
        loadedChunks.add("0,0");
        registry.showAll(List.of(A));
        registry.showAll(List.of(A));
        assertEquals(2, live(), "one each again after reloading");
        assertEquals(TerminalNeon.Display.NO_PRICE, modelOf(A).screen(), "rebuilt from the stock as it is now");
    }

    @Test
    void aRestartRebuildsTheScreensFromTheTerminalsThemselves() {
        statuses.put(A, SELLABLE);
        statuses.put(B, UNSELLABLE);
        registry.showAll(List.of(A, B));
        registry.clear(); // onDisable: the displays are not saved with the world
        assertEquals(0, live());

        registry.showAll(List.of(A, B)); // the next start finds the same terminals

        assertEquals(2, live());
        assertEquals(TerminalNeon.Display.WORK, modelOf(A).screen());
        assertEquals(TerminalNeon.Display.NO_PRICE, modelOf(B).screen());
    }

    @Test
    void lightChangesAreAppliedWithoutANewDisplay() {
        registry.show(A);
        light = new TerminalModel.Light(14, 15);

        registry.validate();

        assertEquals(1, spawned.size());
        assertEquals(new TerminalModel.Light(14, 15), spawned.getFirst().light);
    }

    @Test
    void aNewFrontReplacesTheModel() {
        registry.show(A);
        fronts.put(A, BlockFace.WEST);

        assertTrue(registry.show(A));

        assertTrue(spawned.getFirst().removed);
        assertEquals(BlockFace.WEST, spawned.getLast().front);
        assertEquals(1, live());
    }

    @Test
    void shuttingDownRemovesEveryModelAndTimer() {
        registry.showAll(List.of(A, B));
        registry.sold(A);
        registry.changed(B);

        registry.clear();

        assertEquals(0, live());
        assertEquals(0, registry.size());
        assertEquals(0, timer.pending() - 1, "only the batched re-check is left, and it finds nothing");
        timer.advance(100);
        assertEquals(2, spawned.size(), "nothing came back");
    }

    // --- the neon screen ---

    @Test
    void anEmptyTerminalShowsSell() {
        registry.show(A);

        assertEquals(TerminalNeon.Display.SELL, modelOf(A).screen());
    }

    @Test
    void aHopperFillingTheTerminalTurnsItToWorkAfterOneBatchedRecheck() {
        registry.show(A);
        statuses.put(A, SELLABLE);
        int reads = statusReads;

        for (int item = 0; item < 64; item++) {
            registry.changed(A); // one InventoryMoveItemEvent per item
        }
        assertEquals(TerminalNeon.Display.SELL, modelOf(A).screen(), "not on every item");
        timer.advance(TerminalModelRegistry.RECHECK_TICKS);

        assertEquals(TerminalNeon.Display.WORK, modelOf(A).screen());
        assertEquals(reads + 1, statusReads, "the barrel is read once for 64 items");
        assertEquals(1, spawned.size(), "the same display, a new item");
    }

    @Test
    void aPaidSaleShowsSoldForFortyTicksThenTheCurrentStock() {
        statuses.put(A, SELLABLE);
        registry.show(A);
        statuses.put(A, EMPTY); // the sell cycle took the stock

        registry.sold(A);
        assertEquals(TerminalNeon.Display.SOLD, modelOf(A).screen());
        timer.advance(TerminalNeon.SOLD_TICKS - 1);
        assertEquals(TerminalNeon.Display.SOLD, modelOf(A).screen(), "still within two seconds");
        timer.advance(1);

        assertEquals(TerminalNeon.Display.SELL, modelOf(A).screen());
        assertEquals(List.of(TerminalNeon.Display.WORK, TerminalNeon.Display.SOLD, TerminalNeon.Display.SELL), modelOf(A).screens);
        assertEquals(1, spawned.size(), "no display was made for the change");
    }

    @Test
    void afterSoldTheScreenFollowsWhatIsLeft() {
        statuses.put(A, SELLABLE);
        registry.show(A);
        registry.sold(A); // some stock was not reserved in time and is still sellable

        timer.advance(TerminalNeon.SOLD_TICKS);
        assertEquals(TerminalNeon.Display.WORK, modelOf(A).screen());

        statuses.put(A, UNSELLABLE);
        registry.sold(A);
        timer.advance(TerminalNeon.SOLD_TICKS);
        assertEquals(TerminalNeon.Display.NO_PRICE, modelOf(A).screen(), "only unsold junk left");
    }

    @Test
    void aSecondSaleRestartsTheTwoSecondsWithoutASecondTimer() {
        statuses.put(A, SELLABLE);
        registry.show(A);
        registry.sold(A);
        timer.advance(30);

        registry.sold(A);
        assertEquals(1, timer.pending(), "the first timer was cancelled");
        timer.advance(30);
        assertEquals(TerminalNeon.Display.SOLD, modelOf(A).screen(), "60 ticks after the first sale, 30 after the second");
        timer.advance(10);
        assertEquals(TerminalNeon.Display.WORK, modelOf(A).screen());
        assertEquals(List.of(TerminalNeon.Display.WORK, TerminalNeon.Display.SOLD, TerminalNeon.Display.WORK), modelOf(A).screens,
                "SOLD! once, not flickering");
    }

    @Test
    void noSaleMeansNoSold() {
        statuses.put(A, SELLABLE);
        registry.show(A);

        registry.validate(); // a cycle with a rejected or failed sale changes nothing
        timer.advance(100);

        assertFalse(modelOf(A).screens.contains(TerminalNeon.Display.SOLD));
    }

    @Test
    void aSaleAtATerminalWithoutAModelIsIgnored() {
        registry.sold(A);

        assertFalse(registry.isSold(A));
        assertEquals(0, timer.pending());
        assertTrue(spawned.isEmpty());
    }

    @Test
    void aTerminalThatCannotSellShowsSellNotWorkAndChangesWhenTheOwnerReturns() {
        statuses.put(A, new TerminalNeon.Status(TerminalNeon.Stock.SELLABLE, false, false)); // owner offline
        registry.show(A);
        assertEquals(TerminalNeon.Display.SELL, modelOf(A).screen());

        statuses.put(A, SELLABLE);
        registry.changedAll(); // the owner joined
        timer.advance(TerminalModelRegistry.RECHECK_TICKS);

        assertEquals(TerminalNeon.Display.WORK, modelOf(A).screen());
    }

    @Test
    void aPauseOrAnExpiredClaimIsPickedUpByTheMinuteCheck() {
        statuses.put(A, SELLABLE);
        registry.show(A);
        statuses.put(A, new TerminalNeon.Status(TerminalNeon.Stock.SELLABLE, false, false));

        registry.validate();

        assertEquals(TerminalNeon.Display.SELL, modelOf(A).screen());
    }

    @Test
    void anUnchangedStateSendsNothing() {
        statuses.put(A, SELLABLE);
        registry.show(A);

        registry.refresh(A);
        registry.validate();
        registry.changed(A);
        timer.advance(TerminalModelRegistry.RECHECK_TICKS);

        assertEquals(List.of(TerminalNeon.Display.WORK), modelOf(A).screens, "the item is only replaced when the state changes");
    }

    @Test
    void changesAtAnUnshownTerminalAreIgnored() {
        registry.changed(A);

        assertEquals(0, timer.pending());
        assertNull(registry.neon(A));
    }
}
