package com.ourserver.gamecore.sidebar;

import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.Wallet;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * The balance each shown sidebar knows, and its lookups (MS-108). Main thread only, except that a
 * finished lookup hands its result to {@code mainThread}.
 *
 * <ul>
 *   <li>One session per login: a result that arrives after its session closed, or after a newer
 *       login opened another, is dropped.</li>
 *   <li>At most one lookup per player at a time, so a slow database never gets more sidebar work
 *       queued than there are players online.</li>
 *   <li>A missing wallet or a failed lookup gives an empty balance, shown as {@code -}. Lookups only
 *       read: a wallet is never created here.</li>
 * </ul>
 *
 * <p>Public so the TAB dashboard can keep its own sessions the same way; it does not share the sidebar's.
 */
public final class SidebarSessions {

    private final Function<UUID, CompletableFuture<Optional<Wallet>>> lookup;
    private final Executor mainThread;
    private final BiConsumer<UUID, Optional<Money>> updated;
    private final BiConsumer<UUID, Throwable> failed;
    private final Map<UUID, Session> sessions = new HashMap<>();

    /**
     * @param lookup     reads a wallet without creating it ({@code WalletService.wallet})
     * @param mainThread runs a finished lookup's result on the main thread
     * @param updated    told on the main thread when a session's balance was read again
     * @param failed     told on the main thread of the first failed lookup of a session, and of the
     *                   first one after a success
     */
    public SidebarSessions(Function<UUID, CompletableFuture<Optional<Wallet>>> lookup, Executor mainThread,
                    BiConsumer<UUID, Optional<Money>> updated, BiConsumer<UUID, Throwable> failed) {
        this.lookup = Objects.requireNonNull(lookup, "lookup");
        this.mainThread = Objects.requireNonNull(mainThread, "mainThread");
        this.updated = Objects.requireNonNull(updated, "updated");
        this.failed = Objects.requireNonNull(failed, "failed");
    }

    /** Starts a session with an unknown balance, replacing an older one of the same player. */
    public void open(UUID player) {
        sessions.put(Objects.requireNonNull(player, "player"), new Session());
    }

    public void close(UUID player) {
        sessions.remove(player);
    }

    public boolean isOpen(UUID player) {
        return sessions.containsKey(player);
    }

    /** The last balance read for this session, empty if unknown. */
    public Optional<Money> balance(UUID player) {
        Session session = sessions.get(player);
        return session == null ? Optional.empty() : session.balance;
    }

    /** Starts reading the balance again, unless the session is closed or a read is still running. */
    public void refresh(UUID player) {
        Session session = sessions.get(player);
        if (session == null || session.reading) {
            return;
        }
        session.reading = true;
        CompletableFuture<Optional<Wallet>> started;
        try {
            started = lookup.apply(player);
        } catch (RuntimeException e) {
            started = CompletableFuture.failedFuture(e);
        }
        // Usually completes on the database thread: nothing but the hand-over happens there.
        started.whenComplete((wallet, failure) -> {
            Optional<Money> balance = failure != null || wallet == null
                    ? Optional.empty() : wallet.map(Wallet::balance);
            try {
                mainThread.execute(() -> finish(player, session, balance, failure));
            } catch (RuntimeException ignored) {
                // The plugin is being disabled and its scheduler refuses work: the sidebar is going away.
            }
        });
    }

    private void finish(UUID player, Session session, Optional<Money> balance, Throwable failure) {
        if (sessions.get(player) != session) {
            return;
        }
        session.reading = false;
        session.balance = balance;
        if (failure != null) {
            if (!session.failing) {
                session.failing = true;
                failed.accept(player, failure);
            }
        } else {
            session.failing = false;
        }
        updated.accept(player, balance);
    }

    // One login's sidebar; compared by identity.
    private static final class Session {
        private Optional<Money> balance = Optional.empty();
        private boolean reading;
        private boolean failing;
    }
}
