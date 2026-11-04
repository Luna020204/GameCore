package com.ourserver.gamecore.identity;

import com.ourserver.gamecore.database.DatabaseException;
import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import com.ourserver.gamecore.identity.PlayerAccountService.LoginRecord;
import com.ourserver.gamecore.identity.PlayerAccountService.LoginWork;
import net.kyori.adventure.text.Component;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent.Result;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static com.ourserver.gamecore.identity.PlayerAccountServiceTest.awaitLatch;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerLoginHandlerTest {

    private static final long WAIT_SECONDS = 30;
    private static final Duration SHORT = Duration.ofMillis(100);
    private static final Duration LONG = Duration.ofSeconds(WAIT_SECONDS);
    private static final UUID STEVE = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final Optional<Component> REFUSED = Optional.of(PlayerLoginHandler.REFUSED);

    @TempDir
    Path tempDir;

    private final Logger logger = Logger.getLogger(PlayerLoginHandlerTest.class.getName() + "." + UUID.randomUUID());
    private final List<LogRecord> logs = Collections.synchronizedList(new ArrayList<>());
    private DatabaseManager database;
    private PlayerAccountService accounts;

    @BeforeEach
    void open() throws Exception {
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logs.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        database = new DatabaseManager(tempDir.resolve("gamecore.db"), logger);
        database.open().get(WAIT_SECONDS, TimeUnit.SECONDS);
        new MigrationRunner(Migrations.all(), Clock.systemUTC(), logger).migrate(database).get(WAIT_SECONDS, TimeUnit.SECONDS);
        accounts = new PlayerAccountService(database, Clock.systemUTC());
    }

    @AfterEach
    void close() {
        database.close();
    }

    // --- with the real service ---

    @Test
    void allowedLoginRecordsTheAccountAndContinues() throws Exception {
        PlayerLoginHandler handler = new PlayerLoginHandler(accounts, LONG, logger);

        assertEquals(Optional.empty(), handler.admit(Result.ALLOWED, STEVE, "Steve"));

        assertTrue(accounts.find(STEVE).get(WAIT_SECONDS, TimeUnit.SECONDS).isPresent());
        assertTrue(logged(Level.INFO, "New player account: Steve (" + STEVE + ")"));
        assertEquals(Optional.empty(), handler.admit(Result.ALLOWED, STEVE, "Steve"));
        assertTrue(logged(Level.FINE, "Player account found: Steve"));
        awaitTrue(() -> handler.pendingWork() == 0);
        assertEquals(0, handler.waitingLogins());
    }

    @Test
    void loginAlreadyRefusedByOthersIsLeftAloneAndRecordsNothing() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        PlayerLoginHandler handler = new PlayerLoginHandler((id, name) -> {
            calls.incrementAndGet();
            return accounts.startLogin(id, name);
        }, LONG, logger);

        for (Result refused : Result.values()) {
            if (refused != Result.ALLOWED) {
                assertEquals(Optional.empty(), handler.admit(refused, STEVE, "Steve"));
            }
        }

        assertEquals(0, calls.get());
        assertEquals(Optional.empty(), accounts.find(STEVE).get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(0, handler.pendingWork());
    }

    @Test
    void closedDatabaseRefusesTheLogin() {
        PlayerLoginHandler handler = new PlayerLoginHandler(accounts, LONG, logger);
        database.close();

        assertEquals(REFUSED, handler.admit(Result.ALLOWED, STEVE, "Steve"));
        assertTrue(logged(Level.WARNING, "Refused login of Steve"));
        assertEquals(0, handler.pendingWork());
    }

    @Test
    void failedDatabaseRefusesTheLogin() throws Exception {
        PlayerLoginHandler handler = new PlayerLoginHandler(accounts, LONG, logger);
        CompletableFuture<Object> fatal = database.submit(c -> {
            throw new AssertionError("simulated JVM error on the database thread");
        });
        try {
            fatal.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException expected) {
            // the manager is FAILED now
        }
        assertTrue(database.isFailed());

        assertEquals(REFUSED, handler.admit(Result.ALLOWED, STEVE, "Steve"));
        assertEquals(0, handler.pendingWork());
    }

    @Test
    void invalidNameIsRefused() {
        PlayerLoginHandler handler = new PlayerLoginHandler(accounts, LONG, logger);

        assertEquals(REFUSED, handler.admit(Result.ALLOWED, STEVE, " "));
        assertEquals(0, handler.pendingWork());
    }

    @Test
    void timedOutLoginIsRefusedButTheWorkStillCompletesAndKeepsItsPermitUntilThen() throws Exception {
        PlayerLoginHandler handler = new PlayerLoginHandler(accounts, SHORT, logger);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Object> blocker = database.submit(c -> {
            awaitLatch(release);
            return null;
        });

        assertEquals(REFUSED, handler.admit(Result.ALLOWED, STEVE, "Steve"));
        assertTrue(logged(Level.WARNING, "may still complete later"));
        // The login stopped waiting, but its database work is still queued: the permit stays taken.
        assertEquals(1, handler.pendingWork());
        assertEquals(0, handler.waitingLogins());

        release.countDown();
        blocker.get(WAIT_SECONDS, TimeUnit.SECONDS);
        awaitTrue(() -> handler.pendingWork() == 0);
        PlayerAccount late = accounts.find(STEVE).get(WAIT_SECONDS, TimeUnit.SECONDS).orElseThrow();

        // The next login finds the account the late work created.
        PlayerLoginHandler patient = new PlayerLoginHandler(accounts, LONG, logger);
        assertEquals(Optional.empty(), patient.admit(Result.ALLOWED, STEVE, "Steve"));
        assertTrue(logged(Level.FINE, "Player account found: Steve"));
        assertEquals(late.firstSeenAt(),
                accounts.find(STEVE).get(WAIT_SECONDS, TimeUnit.SECONDS).orElseThrow().firstSeenAt());
    }

    // --- with controlled futures ---

    @Test
    void databaseErrorIsRefusedAndReturnsThePermit() {
        PlayerLoginHandler handler = new PlayerLoginHandler((id, name) -> asWork(CompletableFuture.failedFuture(
                new DatabaseException("Database operation failed", new SQLException("disk I/O error")))), LONG, logger);

        assertEquals(REFUSED, handler.admit(Result.ALLOWED, STEVE, "Steve"));
        assertTrue(logged(Level.WARNING, "could not be recorded"));
        assertEquals(0, handler.pendingWork());
    }

    @Test
    void workThatCannotBeQueuedReturnsThePermit() {
        PlayerLoginHandler throwing = new PlayerLoginHandler((id, name) -> {
            throw new IllegalStateException("Database is closed");
        }, LONG, logger);
        PlayerLoginHandler nullFuture = new PlayerLoginHandler((id, name) -> null, LONG, logger);

        for (int i = 0; i < PlayerLoginHandler.MAX_PENDING_WORK + 5; i++) {
            assertEquals(REFUSED, throwing.admit(Result.ALLOWED, STEVE, "Steve"));
            assertEquals(REFUSED, nullFuture.admit(Result.ALLOWED, STEVE, "Steve"));
        }
        assertEquals(0, throwing.pendingWork());
        assertEquals(0, nullFuture.pendingWork());
    }

    @Test
    void interruptedLoginIsRefusedKeepsTheInterruptAndThePermitUntilTheWorkEnds() {
        CompletableFuture<LoginRecord> work = new CompletableFuture<>();
        PlayerLoginHandler handler = new PlayerLoginHandler((id, name) -> asWork(work), LONG, logger);

        Thread.currentThread().interrupt();
        Optional<Component> result;
        try {
            result = handler.admit(Result.ALLOWED, STEVE, "Steve");
        } finally {
            assertTrue(Thread.interrupted(), "interrupt status must be restored");
        }

        assertEquals(REFUSED, result);
        assertTrue(logged(Level.WARNING, "interrupted"));
        assertEquals(1, handler.pendingWork());
        work.complete(record(false));
        assertEquals(0, handler.pendingWork());
    }

    @Test
    void cancelledWaitIsRefusedAndThePermitFollowsTheWork() {
        CompletableFuture<LoginRecord> databaseFuture = new CompletableFuture<>();
        LoginWork work = asWork(databaseFuture);
        work.result().cancel(false);
        PlayerLoginHandler handler = new PlayerLoginHandler((id, name) -> work, LONG, logger);

        assertEquals(REFUSED, handler.admit(Result.ALLOWED, STEVE, "Steve"));
        assertTrue(logged(Level.WARNING, "waiting for the account record was cancelled"));
        assertEquals(1, handler.pendingWork());

        databaseFuture.complete(record(true));
        assertEquals(0, handler.pendingWork());
    }

    @Test
    void thirtyTwoUnfinishedRecordsAreAllowedAndTheThirtyThirdIsRefusedAtOnce() throws Exception {
        List<CompletableFuture<LoginRecord>> works = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger calls = new AtomicInteger();
        PlayerLoginHandler handler = new PlayerLoginHandler((id, name) -> {
            calls.incrementAndGet();
            CompletableFuture<LoginRecord> work = new CompletableFuture<>();
            works.add(work);
            return asWork(work);
        }, LONG, logger);

        ExecutorService threads = Executors.newFixedThreadPool(PlayerLoginHandler.MAX_PENDING_WORK);
        try {
            List<Future<Optional<Component>>> logins = new ArrayList<>();
            for (int i = 0; i < PlayerLoginHandler.MAX_PENDING_WORK; i++) {
                UUID id = new UUID(0, i);
                logins.add(threads.submit(() -> handler.admit(Result.ALLOWED, id, "Player")));
            }
            awaitTrue(() -> handler.waitingLogins() == PlayerLoginHandler.MAX_PENDING_WORK);
            assertEquals(PlayerLoginHandler.MAX_PENDING_WORK, handler.pendingWork());

            long started = System.nanoTime();
            assertEquals(REFUSED, handler.admit(Result.ALLOWED, STEVE, "Steve"));
            assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(1), "the 33rd must not wait");
            assertEquals(PlayerLoginHandler.MAX_PENDING_WORK, calls.get(), "the 33rd must not queue work");
            assertTrue(logged(Level.WARNING, "32 account records are already waiting"));

            synchronized (works) {
                works.forEach(work -> work.complete(record(true)));
            }
            for (Future<Optional<Component>> login : logins) {
                assertEquals(Optional.empty(), login.get(WAIT_SECONDS, TimeUnit.SECONDS));
            }
        } finally {
            threads.shutdownNow();
        }
        awaitTrue(() -> handler.pendingWork() == 0);
        assertEquals(0, handler.waitingLogins());
    }

    @Test
    void timedOutRecordsKeepTheirPermitsUntilTheDatabaseFinishes() {
        List<LoginWork> works = new ArrayList<>();
        PlayerLoginHandler handler = new PlayerLoginHandler((id, name) -> {
            LoginWork work = asWork(new CompletableFuture<>());
            works.add(work);
            return work;
        }, Duration.ofMillis(10), logger);

        for (int i = 0; i < PlayerLoginHandler.MAX_PENDING_WORK; i++) {
            assertEquals(REFUSED, handler.admit(Result.ALLOWED, new UUID(0, i), "Player"));
        }
        assertEquals(PlayerLoginHandler.MAX_PENDING_WORK, handler.pendingWork());
        assertEquals(REFUSED, handler.admit(Result.ALLOWED, STEVE, "Steve"));
        assertEquals(PlayerLoginHandler.MAX_PENDING_WORK, works.size());

        // Cancelling or completing the future a login waited on is not the end of the work.
        works.forEach(work -> work.result().cancel(false));
        works.get(0).result().complete(record(true));
        assertEquals(PlayerLoginHandler.MAX_PENDING_WORK, handler.pendingWork());

        // Every way the database work can end gives the permit back once.
        finish(works.get(0)).complete(record(true));
        finish(works.get(1)).completeExceptionally(new DatabaseException("Database operation failed", new SQLException("x")));
        finish(works.get(2)).completeExceptionally(new IllegalStateException("Database closed before this work could run"));
        assertEquals(PlayerLoginHandler.MAX_PENDING_WORK - 3, handler.pendingWork());
        // Completing an already completed work does nothing more.
        finish(works.get(0)).complete(record(false));
        finish(works.get(1)).completeExceptionally(new IllegalStateException());
        assertEquals(PlayerLoginHandler.MAX_PENDING_WORK - 3, handler.pendingWork());

        works.subList(3, works.size()).forEach(work -> finish(work).complete(record(false)));
        assertEquals(0, handler.pendingWork());
    }

    @Test
    void cancellingWhileTheRealDatabaseWorkIsStillQueuedKeepsThePermitsAndRefusesThe33rd() throws Exception {
        List<CompletableFuture<LoginRecord>> waitedOn = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        PlayerLoginHandler handler = new PlayerLoginHandler((id, name) -> {
            calls.incrementAndGet();
            LoginWork work = accounts.startLogin(id, name);
            waitedOn.add(work.result());
            return work;
        }, SHORT, logger);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Object> blocker = database.submit(c -> {
            awaitLatch(release);
            return null;
        });

        for (int i = 0; i < PlayerLoginHandler.MAX_PENDING_WORK; i++) {
            assertEquals(REFUSED, handler.admit(Result.ALLOWED, new UUID(0, i), "Player" + i));
        }
        waitedOn.forEach(future -> assertTrue(future.cancel(false)));

        // The database thread is still blocked, so all 32 records are still queued: no permit is back.
        assertEquals(PlayerLoginHandler.MAX_PENDING_WORK, handler.pendingWork());
        long started = System.nanoTime();
        assertEquals(REFUSED, handler.admit(Result.ALLOWED, STEVE, "Steve"));
        assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(1), "the 33rd must not wait");
        assertEquals(PlayerLoginHandler.MAX_PENDING_WORK, calls.get(), "the 33rd must not queue work");

        release.countDown();
        blocker.get(WAIT_SECONDS, TimeUnit.SECONDS);
        awaitTrue(() -> handler.pendingWork() == 0);
        // Cancelling did not stop the work: every queued record was written.
        for (int i = 0; i < PlayerLoginHandler.MAX_PENDING_WORK; i++) {
            assertTrue(accounts.find(new UUID(0, i)).get(WAIT_SECONDS, TimeUnit.SECONDS).isPresent());
        }
        assertEquals(Optional.empty(), accounts.find(STEVE).get(WAIT_SECONDS, TimeUnit.SECONDS));
    }

    @Test
    void permitsAreNeverLostOrReturnedTwiceUnderConcurrency() throws Exception {
        ExecutorService completer = Executors.newFixedThreadPool(4);
        ExecutorService logins = Executors.newFixedThreadPool(48);
        AtomicInteger outstanding = new AtomicInteger();
        AtomicInteger maxOutstanding = new AtomicInteger();
        BiFunction<UUID, String, LoginWork> flaky = (id, name) -> {
            int now = outstanding.incrementAndGet();
            maxOutstanding.accumulateAndGet(now, Math::max);
            ThreadLocalRandom random = ThreadLocalRandom.current();
            int kind = random.nextInt(5);
            if (kind == 0) {
                outstanding.decrementAndGet();
                throw new IllegalStateException("Database is shutting down");
            }
            CompletableFuture<LoginRecord> work = new CompletableFuture<>();
            long delay = random.nextLong(0, 40);
            completer.execute(() -> {
                sleep(delay);
                outstanding.decrementAndGet();
                if (kind == 1) {
                    work.completeExceptionally(new DatabaseException("Database operation failed", new SQLException("x")));
                } else {
                    work.complete(record(kind == 2));
                }
            });
            LoginWork loginWork = asWork(work);
            if (kind == 3) {
                // Some logins have their waited-on future cancelled; the permit must still follow the work.
                loginWork.result().cancel(false);
            }
            return loginWork;
        };
        PlayerLoginHandler handler = new PlayerLoginHandler(flaky, Duration.ofMillis(15), logger);
        try {
            List<Future<Optional<Component>>> results = new ArrayList<>();
            for (int i = 0; i < 2_000; i++) {
                UUID id = new UUID(1, i);
                results.add(logins.submit(() -> handler.admit(Result.ALLOWED, id, "Player")));
            }
            for (Future<Optional<Component>> result : results) {
                result.get(WAIT_SECONDS, TimeUnit.SECONDS);
            }
            awaitTrue(() -> outstanding.get() == 0);
            awaitTrue(() -> handler.pendingWork() == 0);
        } finally {
            logins.shutdownNow();
            completer.shutdownNow();
        }

        // Exactly 0: a lost permit would leave it above 0, a double return below 0.
        assertEquals(0, handler.pendingWork());
        assertEquals(0, handler.waitingLogins());
        assertTrue(maxOutstanding.get() <= PlayerLoginHandler.MAX_PENDING_WORK,
                "at most 32 records may be unfinished at once, saw " + maxOutstanding.get());
    }

    // --- helpers ---

    // Shaped like PlayerAccountService.startLogin: the caller waits on a copy, the permit follows the original.
    private static LoginWork asWork(CompletableFuture<LoginRecord> databaseFuture) {
        return new LoginWork(databaseFuture.copy(), databaseFuture);
    }

    @SuppressWarnings("unchecked")
    private static CompletableFuture<LoginRecord> finish(LoginWork work) {
        return (CompletableFuture<LoginRecord>) work.finished();
    }

    private static LoginRecord record(boolean newAccount) {
        return new LoginRecord(PlayerAccount.firstSeen(STEVE, "Steve", 1_000), newAccount);
    }

    private boolean logged(Level level, String text) {
        synchronized (logs) {
            return logs.stream().anyMatch(r -> r.getLevel().equals(level) && r.getMessage().contains(text));
        }
    }

    private static void awaitTrue(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (!condition.getAsBoolean()) {
            assertFalse(System.nanoTime() > deadline, "condition not reached in time");
            sleep(5);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
