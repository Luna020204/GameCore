package com.ourserver.gamecore.identity;

import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import com.ourserver.gamecore.identity.PlayerAccountService.LoginRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerAccountServiceTest {

    private static final Logger LOGGER = Logger.getLogger(PlayerAccountServiceTest.class.getName());
    private static final long WAIT_SECONDS = 30;
    private static final UUID STEVE = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final UUID ALEX = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");

    @TempDir
    Path tempDir;

    private final MutableClock clock = new MutableClock(1_000);
    private DatabaseManager database;
    private PlayerAccountService accounts;

    @BeforeEach
    void open() throws Exception {
        database = openMigrated();
        accounts = new PlayerAccountService(database, clock);
    }

    @AfterEach
    void close() {
        database.close();
    }

    @Test
    void firstLoginCreatesTheAccount() throws Exception {
        LoginRecord record = await(accounts.recordLogin(STEVE, "Steve"));

        assertTrue(record.newAccount());
        assertEquals(new PlayerAccount(STEVE, "Steve", 1_000, 1_000), record.account());
        assertEquals(1, rowCount());
    }

    @Test
    void reloginFindsTheSameAccountWithoutADuplicate() throws Exception {
        await(accounts.recordLogin(STEVE, "Steve"));
        clock.set(5_000);

        LoginRecord again = await(accounts.recordLogin(STEVE, "Steve"));

        assertFalse(again.newAccount());
        assertEquals(new PlayerAccount(STEVE, "Steve", 1_000, 5_000), again.account());
        assertEquals(1, rowCount());
    }

    @Test
    void renamedPlayerKeepsTheAccountAndFirstSeen() throws Exception {
        await(accounts.recordLogin(STEVE, "Steve"));
        clock.set(9_000);

        LoginRecord renamed = await(accounts.recordLogin(STEVE, "NotSteve"));

        assertFalse(renamed.newAccount());
        assertEquals(new PlayerAccount(STEVE, "NotSteve", 1_000, 9_000), renamed.account());
        assertEquals(1, rowCount());
    }

    @Test
    void offlinePlayersAreFoundByUuid() throws Exception {
        await(accounts.recordLogin(STEVE, "Steve"));
        await(accounts.recordLogin(ALEX, "Alex"));

        // No player object is involved: the lookup needs only the UUID.
        assertEquals(Optional.of(new PlayerAccount(STEVE, "Steve", 1_000, 1_000)), await(accounts.find(STEVE)));
        assertEquals("Alex", await(accounts.find(ALEX)).orElseThrow().lastKnownName());
        assertEquals(Optional.empty(), await(accounts.find(UUID.fromString("00000000-0000-0000-0000-000000000001"))));
    }

    @Test
    void accountsSurviveARestart() throws Exception {
        await(accounts.recordLogin(STEVE, "Steve"));
        database.close();

        database = openMigrated();
        accounts = new PlayerAccountService(database, clock);
        clock.set(2_000);

        assertEquals(Optional.of(new PlayerAccount(STEVE, "Steve", 1_000, 1_000)), await(accounts.find(STEVE)));
        assertFalse(await(accounts.recordLogin(STEVE, "Steve")).newAccount());
    }

    @Test
    void loginTimeIsTakenWhenTheLoginIsRecordedNotWhenTheDatabaseRunsIt() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Object> blocker = database.submit(c -> {
            awaitLatch(release);
            return null;
        });
        clock.set(3_000);
        CompletableFuture<LoginRecord> login = accounts.recordLogin(STEVE, "Steve");
        clock.set(8_000);
        release.countDown();
        await(blocker);

        assertEquals(new PlayerAccount(STEVE, "Steve", 3_000, 3_000), await(login).account());
    }

    @Test
    void cancellingTheReturnedFutureDoesNotStopOrEndTheDatabaseWork() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Object> blocker = database.submit(c -> {
            awaitLatch(release);
            return null;
        });
        PlayerAccountService.LoginWork work = accounts.startLogin(STEVE, "Steve");
        CompletableFuture<LoginRecord> viaPublicApi = accounts.recordLogin(ALEX, "Alex");

        assertTrue(work.result().cancel(false));
        assertTrue(viaPublicApi.cancel(false));
        // The work is still queued behind the blocker, and its own future says so.
        assertFalse(work.finished().isDone());

        release.countDown();
        await(blocker);
        work.finished().get(WAIT_SECONDS, TimeUnit.SECONDS);
        assertTrue(work.finished().isDone());
        assertTrue(await(accounts.find(STEVE)).isPresent());
        assertTrue(await(accounts.find(ALEX)).isPresent());
    }

    @Test
    void invalidNameEndsAtOnceWithoutDatabaseWork() {
        PlayerAccountService.LoginWork work = accounts.startLogin(STEVE, " ");

        assertTrue(work.finished().isDone());
        assertInstanceOf(IllegalArgumentException.class, failureOf(work.result()));
    }

    @Test
    void concurrentLoginsOfOneUuidCreateOneAccount() throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<CompletableFuture<LoginRecord>> logins = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                String name = "Steve" + i;
                logins.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    return accounts.recordLogin(STEVE, name);
                }, threads).thenCompose(future -> future));
            }
            start.countDown();

            int created = 0;
            for (CompletableFuture<LoginRecord> login : logins) {
                if (await(login).newAccount()) {
                    created++;
                }
            }
            assertEquals(1, created);
            assertEquals(1, rowCount());
        } finally {
            threads.shutdownNow();
        }
    }

    @Test
    void invalidNameFailsWithoutTouchingTheDatabase() throws Exception {
        for (String name : new String[] {"", "  ", "a".repeat(65)}) {
            Throwable failure = failureOf(accounts.recordLogin(STEVE, name));
            assertInstanceOf(IllegalArgumentException.class, failure);
        }
        assertInstanceOf(NullPointerException.class, failureOf(accounts.recordLogin(STEVE, null)));
        assertEquals(0, rowCount());
    }

    @Test
    void closedDatabaseFailsTheLogin() {
        database.close();

        assertInstanceOf(IllegalStateException.class, failureOf(accounts.recordLogin(STEVE, "Steve")));
        assertInstanceOf(IllegalStateException.class, failureOf(accounts.find(STEVE)));
    }

    // --- helpers ---

    private DatabaseManager openMigrated() throws Exception {
        DatabaseManager manager = new DatabaseManager(tempDir.resolve("gamecore.db"), LOGGER);
        await(manager.open());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(manager));
        return manager;
    }

    private int rowCount() throws Exception {
        return await(database.submit(c -> {
            try (PreparedStatement statement = c.prepareStatement("SELECT count(*) FROM players");
                 ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }));
    }

    static void awaitLatch(CountDownLatch latch) {
        try {
            assertTrue(latch.await(WAIT_SECONDS, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static Throwable failureOf(CompletableFuture<?> future) {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> future.get(WAIT_SECONDS, TimeUnit.SECONDS));
        return e.getCause();
    }

    /** A clock the test moves by hand. */
    static final class MutableClock extends Clock {

        private final AtomicLong millis;

        MutableClock(long millis) {
            this.millis = new AtomicLong(millis);
        }

        void set(long value) {
            millis.set(value);
        }

        @Override
        public long millis() {
            return millis.get();
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis());
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }
    }
}
