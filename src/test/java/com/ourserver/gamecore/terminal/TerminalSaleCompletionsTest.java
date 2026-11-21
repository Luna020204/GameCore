package com.ourserver.gamecore.terminal;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalSaleCompletionsTest {

    @Test
    void shutdownDrainsAcceptedDatabaseResultsOnceOnTheDrainingThread() throws Exception {
        TerminalSaleCompletions completions = new TerminalSaleCompletions();
        List<Thread> completedOn = new ArrayList<>();
        boolean queued = CompletableFuture.supplyAsync(
                () -> completions.add(() -> completedOn.add(Thread.currentThread()))).get(5, TimeUnit.SECONDS);

        assertTrue(queued);
        assertTrue(completedOn.isEmpty());
        completions.close();
        completions.drain();
        completions.drain();

        assertEquals(List.of(Thread.currentThread()), completedOn);
    }

    @Test
    void lateResultsAreRejectedWithoutExecutingTheirCallbacks() {
        TerminalSaleCompletions completions = new TerminalSaleCompletions();
        completions.close();

        assertFalse(completions.add(() -> {
            throw new AssertionError("Late completion executed");
        }));
        completions.drain();
    }
}
