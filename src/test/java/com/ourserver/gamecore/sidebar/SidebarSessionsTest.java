package com.ourserver.gamecore.sidebar;

import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.Wallet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** MS-108: balance lookups of the sidebar, one per player at a time, and only for the login that asked. */
class SidebarSessionsTest {

    private static final UUID PLAYER = UUID.randomUUID();

    // Lookups started, in order; each test completes them as the database would.
    private final List<CompletableFuture<Optional<Wallet>>> lookups = new ArrayList<>();
    // Work handed to the "main thread"; run with runMainThread().
    private final Queue<Runnable> mainThread = new ArrayDeque<>();
    private final List<Optional<Money>> updates = new ArrayList<>();
    private final List<Throwable> failures = new ArrayList<>();
    private SidebarSessions sessions;

    @BeforeEach
    void setUp() {
        sessions = new SidebarSessions(id -> {
            CompletableFuture<Optional<Wallet>> lookup = new CompletableFuture<>();
            lookups.add(lookup);
            return lookup;
        }, mainThread::add, (id, balance) -> updates.add(balance), (id, failure) -> failures.add(failure));
    }

    private void runMainThread() {
        while (!mainThread.isEmpty()) {
            mainThread.poll().run();
        }
    }

    private static Optional<Wallet> wallet(long minor) {
        return Optional.of(new Wallet(PLAYER, Money.ofMinor(minor), 1L, 1L));
    }

    @Test
    void aReadBalanceIsKeptAndReportedOnTheMainThread() {
        sessions.open(PLAYER);
        sessions.refresh(PLAYER);
        lookups.getFirst().complete(wallet(2_500));

        assertTrue(updates.isEmpty(), "nothing may change before the main thread runs it");
        runMainThread();

        assertEquals(List.of(Optional.of(Money.ofMinor(2_500))), updates);
        assertEquals(Optional.of(Money.ofMinor(2_500)), sessions.balance(PLAYER));
    }

    @Test
    void aNewSessionStartsUnknown() {
        sessions.open(PLAYER);

        assertEquals(Optional.empty(), sessions.balance(PLAYER));
        assertEquals(Optional.empty(), sessions.balance(UUID.randomUUID()));
    }

    @Test
    void noWalletIsUnknownAndNothingIsLogged() {
        sessions.open(PLAYER);
        sessions.refresh(PLAYER);
        lookups.getFirst().complete(Optional.empty());
        runMainThread();

        assertEquals(List.of(Optional.<Money>empty()), updates);
        assertTrue(failures.isEmpty());
    }

    @Test
    void aFailedReadShowsUnknownInsteadOfTheOldBalanceAndIsLoggedOncePerStreak() {
        sessions.open(PLAYER);
        sessions.refresh(PLAYER);
        lookups.get(0).complete(wallet(100));
        runMainThread();

        sessions.refresh(PLAYER);
        lookups.get(1).completeExceptionally(new IllegalStateException("database busy"));
        runMainThread();
        assertEquals(Optional.empty(), sessions.balance(PLAYER));
        sessions.refresh(PLAYER);
        lookups.get(2).completeExceptionally(new IllegalStateException("database busy"));
        runMainThread();
        assertEquals(1, failures.size(), "a failing database is logged once, not every refresh");

        sessions.refresh(PLAYER);
        lookups.get(3).complete(wallet(300));
        sessions.refresh(PLAYER); // still running: not started again
        runMainThread();
        sessions.refresh(PLAYER);
        lookups.get(4).completeExceptionally(new IllegalStateException("again"));
        runMainThread();

        assertEquals(5, lookups.size());
        assertEquals(2, failures.size(), "a failure after a success is logged again");
    }

    @Test
    void onlyOneReadPerPlayerRunsAtATime() {
        sessions.open(PLAYER);
        sessions.refresh(PLAYER);
        sessions.refresh(PLAYER);
        sessions.refresh(PLAYER);

        assertEquals(1, lookups.size());
        lookups.getFirst().complete(wallet(1));
        runMainThread();
        sessions.refresh(PLAYER);
        assertEquals(2, lookups.size());
    }

    @Test
    void aClosedSessionIsNeitherReadNorUpdated() {
        sessions.refresh(PLAYER);
        assertTrue(lookups.isEmpty(), "no session, no read");

        sessions.open(PLAYER);
        sessions.refresh(PLAYER);
        sessions.close(PLAYER);
        lookups.getFirst().complete(wallet(9));
        runMainThread();

        assertTrue(updates.isEmpty());
        assertFalse(sessions.isOpen(PLAYER));
    }

    @Test
    void aReadOfAnEarlierLoginNeverReachesTheNextOne() {
        sessions.open(PLAYER);
        sessions.refresh(PLAYER);
        sessions.close(PLAYER);
        sessions.open(PLAYER); // logged in again before the first read finished
        sessions.refresh(PLAYER);
        assertEquals(2, lookups.size(), "the new login reads on its own");

        lookups.get(0).complete(wallet(1));
        runMainThread();
        assertTrue(updates.isEmpty());
        assertEquals(Optional.empty(), sessions.balance(PLAYER));

        lookups.get(1).complete(wallet(2));
        runMainThread();
        assertEquals(Optional.of(Money.ofMinor(2)), sessions.balance(PLAYER));
    }

    @Test
    void aLookupThatThrowsIsAFailedRead() {
        SidebarSessions throwing = new SidebarSessions(id -> {
            throw new IllegalStateException("database closed");
        }, Runnable::run, (id, balance) -> updates.add(balance), (id, failure) -> failures.add(failure));
        throwing.open(PLAYER);

        throwing.refresh(PLAYER);

        assertEquals(List.of(Optional.<Money>empty()), updates);
        assertEquals(1, failures.size());
    }

    @Test
    void aSchedulerThatRefusesWorkWhileDisablingIsIgnored() {
        SidebarSessions refusing = new SidebarSessions(id -> CompletableFuture.completedFuture(wallet(1)), runnable -> {
            throw new IllegalStateException("plugin disabled");
        }, (id, balance) -> updates.add(balance), (id, failure) -> failures.add(failure));
        refusing.open(PLAYER);

        assertDoesNotThrow(() -> refusing.refresh(PLAYER));
        assertTrue(updates.isEmpty());
    }
}
