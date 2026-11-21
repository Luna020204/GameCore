package com.ourserver.gamecore.terminal;

import java.util.ArrayDeque;
import java.util.Queue;

/** Receives database results from any thread. Only the server thread drains or closes it. */
final class TerminalSaleCompletions {

    private final Queue<Runnable> pending = new ArrayDeque<>();
    private boolean closed;

    synchronized boolean add(Runnable completion) {
        if (closed) {
            return false;
        }
        pending.add(completion);
        return true;
    }

    synchronized void close() {
        closed = true;
    }

    void drain() {
        Runnable completion;
        while ((completion = poll()) != null) {
            completion.run();
        }
    }

    private synchronized Runnable poll() {
        return pending.poll();
    }
}
