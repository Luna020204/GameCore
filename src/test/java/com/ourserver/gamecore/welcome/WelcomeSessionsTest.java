package com.ourserver.gamecore.welcome;

import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One line per step, once each, only to that player, and nothing after they leave. */
class WelcomeSessionsTest {

    private static final UUID ALICE = UUID.randomUUID();
    private static final UUID BOB = UUID.randomUUID();
    private static final List<Component> LINES = List.of(Component.text("1"), Component.text("2"), Component.text("3"));

    /** A scheduler the test drives by hand. */
    private static final class FakeTicker implements WelcomeSessions.Ticker {
        final List<Runnable> steps = new ArrayList<>();
        final Set<Runnable> cancelled = new HashSet<>();
        final List<long[]> timings = new ArrayList<>();

        @Override
        public Runnable every(long delayTicks, long periodTicks, Runnable step) {
            steps.add(step);
            timings.add(new long[] {delayTicks, periodTicks});
            return () -> cancelled.add(step);
        }

        /** Runs every task that is not cancelled once, like one period passing. */
        void tick() {
            for (Runnable step : List.copyOf(steps)) {
                if (!cancelled.contains(step)) {
                    step.run();
                }
            }
        }

        int live() {
            return (int) steps.stream().filter(step -> !cancelled.contains(step)).count();
        }
    }

    private final FakeTicker ticker = new FakeTicker();
    private final Map<UUID, List<String>> chats = new HashMap<>();
    private final Set<UUID> online = new HashSet<>(Set.of(ALICE, BOB));
    private final WelcomeSessions sessions = new WelcomeSessions(ticker, id -> online.contains(id)
            ? Optional.of((Consumer<Component>) line -> chats.computeIfAbsent(id, key -> new ArrayList<>())
                    .add(((net.kyori.adventure.text.TextComponent) line).content()))
            : Optional.empty());

    @Test
    void eachLineArrivesOnceInOrderAndThenItStops() {
        sessions.start(ALICE, LINES, 10, 8);

        assertEquals(10, ticker.timings.getFirst()[0]);
        assertEquals(8, ticker.timings.getFirst()[1]);
        ticker.tick();
        assertEquals(List.of("1"), chats.get(ALICE), "one line per step, not all at once");
        ticker.tick();
        ticker.tick();
        ticker.tick();
        ticker.tick();

        assertEquals(List.of("1", "2", "3"), chats.get(ALICE));
        assertFalse(sessions.isRunning(ALICE));
        assertEquals(0, ticker.live(), "the task is cancelled after the last line");
    }

    @Test
    void onlyTheJoiningPlayerSeesIt() {
        sessions.start(ALICE, LINES, 0, 1);
        ticker.tick();
        ticker.tick();
        ticker.tick();

        assertEquals(List.of("1", "2", "3"), chats.get(ALICE));
        assertFalse(chats.containsKey(BOB));
    }

    @Test
    void quittingStopsTheWelcomeAtOnce() {
        sessions.start(ALICE, LINES, 0, 1);
        ticker.tick();
        sessions.stop(ALICE);
        ticker.tick();
        ticker.tick();

        assertEquals(List.of("1"), chats.get(ALICE));
        assertEquals(0, ticker.live());
    }

    @Test
    void aPlayerGoneBeforeTheNextStepGetsNothingMore() {
        sessions.start(ALICE, LINES, 0, 1);
        ticker.tick();
        online.remove(ALICE);
        ticker.tick();
        online.add(ALICE);
        ticker.tick();

        assertEquals(List.of("1"), chats.get(ALICE));
        assertFalse(sessions.isRunning(ALICE));
        assertEquals(0, ticker.live());
    }

    @Test
    void startingAgainReplacesTheRunningWelcomeWithoutDoublingLines() {
        sessions.start(ALICE, LINES, 0, 1);
        ticker.tick();
        sessions.start(ALICE, LINES, 0, 1);
        ticker.tick();
        ticker.tick();
        ticker.tick();
        ticker.tick();

        assertEquals(List.of("1", "1", "2", "3"), chats.get(ALICE), "the first run stopped after its first line");
        assertEquals(0, ticker.live());
    }

    @Test
    void stopAllEndsEveryWelcome() {
        sessions.start(ALICE, LINES, 0, 1);
        sessions.start(BOB, LINES, 0, 1);
        sessions.stopAll();
        ticker.tick();

        assertTrue(chats.isEmpty());
        assertEquals(0, ticker.live());
        assertFalse(sessions.isRunning(ALICE) || sessions.isRunning(BOB));
    }
}
