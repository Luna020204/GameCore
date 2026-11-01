package com.ourserver.gamecore.identity;

import com.ourserver.gamecore.identity.PlayerAccountService.LoginRecord;
import com.ourserver.gamecore.identity.PlayerAccountService.LoginWork;
import net.kyori.adventure.text.Component;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Decides whether a joining player may continue, after making sure their account is recorded,
 * together with whatever the account service's login participants store, such as the wallet.
 * Runs on the threads the server waits on during login, never on the main thread, and calls no
 * Paper API other than reading the login result it is given.
 *
 * <p>Waiting is bounded twice. Each login waits at most the configured timeout. And at most
 * {@value #MAX_PENDING_WORK} login records may be unfinished in the database at once: a permit is
 * taken before the work is queued and given back only when the database work itself has ended
 * ({@link PlayerAccountService.LoginWork#finished()}), even if the login stopped waiting earlier
 * or the future it waited on was cancelled. Without a permit the login is refused at once, so a
 * stalled database cannot collect an unbounded queue of login work.
 */
public final class PlayerLoginHandler {

    /** Most login records that may be queued or running in the database at the same time. */
    public static final int MAX_PENDING_WORK = 32;

    static final Component REFUSED = Component.text(
            "Could not load your GameCore account. Please try again in a moment.");

    private final BiFunction<UUID, String, LoginWork> startLogin;
    private final Duration timeout;
    private final Logger logger;
    private final Semaphore permits = new Semaphore(MAX_PENDING_WORK);
    private final AtomicInteger waiting = new AtomicInteger();

    public PlayerLoginHandler(PlayerAccountService accounts, Duration timeout, Logger logger) {
        this(Objects.requireNonNull(accounts, "accounts")::startLogin, timeout, logger);
    }

    PlayerLoginHandler(BiFunction<UUID, String, LoginWork> startLogin, Duration timeout, Logger logger) {
        this.startLogin = Objects.requireNonNull(startLogin, "startLogin");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive, got: " + timeout);
        }
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /**
     * Records the login of {@code id} and waits for it, up to the timeout.
     *
     * @param current the login result so far. Anything but {@code ALLOWED} means another plugin
     *                or the server already refused the player: nothing is recorded and nothing changes.
     *                {@link PlayerLoginListener} always passes {@code ALLOWED}: a player refused
     *                earlier does not reach the phase it listens to
     * @return a message to refuse the player with, or empty to let the login continue
     */
    public Optional<Component> admit(AsyncPlayerPreLoginEvent.Result current, UUID id, String name) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(id, "id");
        if (current != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return Optional.empty();
        }
        if (!permits.tryAcquire()) {
            logger.warning("Refused login of " + name + " (" + id + "): " + MAX_PENDING_WORK
                    + " account records are already waiting for the database");
            return Optional.of(REFUSED);
        }
        CompletableFuture<LoginRecord> work = startHoldingPermit(id, name);

        waiting.incrementAndGet();
        try {
            LoginRecord record = work.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (record.newAccount()) {
                logger.info("New player account: " + name + " (" + id + ")");
            } else {
                logger.fine("Player account found: " + name + " (" + id + ")");
            }
            return Optional.empty();
        } catch (TimeoutException e) {
            logger.warning("Refused login of " + name + " (" + id + "): the account record did not finish within "
                    + timeout.toSeconds() + "s (" + waiting.get() + " logins waiting). The database work was"
                    + " not cancelled and may still complete later.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logger.warning("Refused login of " + name + " (" + id + "): interrupted while waiting for the account"
                    + " record. The database work may still complete later.");
        } catch (ExecutionException e) {
            logger.log(Level.WARNING, "Refused login of " + name + " (" + id + "): the account could not be"
                    + " recorded", e.getCause());
        } catch (CancellationException e) {
            logger.warning("Refused login of " + name + " (" + id + "): waiting for the account record was"
                    + " cancelled. The database work was not cancelled and may still complete later.");
        } finally {
            waiting.decrementAndGet();
        }
        return Optional.of(REFUSED);
    }

    // Queues the work and returns its permit exactly once: when the database work itself ends in
    // any way, or at once if queueing it throws. Returns the future to wait on.
    private CompletableFuture<LoginRecord> startHoldingPermit(UUID id, String name) {
        AtomicBoolean returned = new AtomicBoolean();
        Runnable returnPermit = () -> {
            if (returned.compareAndSet(false, true)) {
                permits.release();
            }
        };
        LoginWork work;
        try {
            work = Objects.requireNonNull(startLogin.apply(id, name), "startLogin returned null");
        } catch (RuntimeException | Error e) {
            returnPermit.run();
            return CompletableFuture.failedFuture(e);
        }
        work.finished().whenComplete((ignored, failure) -> returnPermit.run());
        return work.result();
    }

    /** Login records queued or running in the database now, holding a permit. */
    int pendingWork() {
        return MAX_PENDING_WORK - permits.availablePermits();
    }

    /** Login threads waiting in {@link #admit} now. */
    int waitingLogins() {
        return waiting.get();
    }
}
