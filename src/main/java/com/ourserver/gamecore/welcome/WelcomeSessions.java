package com.ourserver.gamecore.welcome;

import net.kyori.adventure.text.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The welcomes being shown, at most one per player: each step sends that player the next line, once,
 * until the last. A player who is gone (quit, or not found when a step runs) gets nothing more, and
 * starting a welcome again replaces the one running. Main thread only; no Paper calls of its own.
 */
final class WelcomeSessions {

    /** Runs {@code step} after {@code delayTicks}, then every {@code periodTicks}; the result cancels it. */
    interface Ticker {
        Runnable every(long delayTicks, long periodTicks, Runnable step);
    }

    private final Ticker ticker;
    private final Function<UUID, Optional<Consumer<Component>>> chat;
    private final Map<UUID, Session> running = new HashMap<>();

    /** @param chat a player's own chat, empty when they are not online */
    WelcomeSessions(Ticker ticker, Function<UUID, Optional<Consumer<Component>>> chat) {
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.chat = Objects.requireNonNull(chat, "chat");
    }

    /** Starts sending {@code lines} to {@code player}, replacing a welcome still running for them. */
    void start(UUID player, List<Component> lines, long delayTicks, long periodTicks) {
        Objects.requireNonNull(player, "player");
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("A welcome needs at least one line");
        }
        stop(player);
        Session session = new Session(player, List.copyOf(lines));
        running.put(player, session);
        session.cancel = ticker.every(delayTicks, periodTicks, session::step);
    }

    /** Sends nothing more to {@code player}, for example when they quit. */
    void stop(UUID player) {
        Session session = running.remove(player);
        if (session != null) {
            session.end();
        }
    }

    void stopAll() {
        List.copyOf(running.keySet()).forEach(this::stop);
    }

    boolean isRunning(UUID player) {
        return running.containsKey(player);
    }

    private final class Session {
        private final UUID player;
        private final List<Component> lines;
        private int next;
        private Runnable cancel;
        private boolean ended;

        Session(UUID player, List<Component> lines) {
            this.player = player;
            this.lines = lines;
        }

        void step() {
            if (ended) {
                return;
            }
            Optional<Consumer<Component>> target = chat.apply(player);
            if (target.isEmpty()) {
                stop(player);
                return;
            }
            target.get().accept(lines.get(next++));
            if (next == lines.size()) {
                stop(player);
            }
        }

        void end() {
            ended = true;
            if (cancel != null) {
                cancel.run();
            }
        }
    }
}
