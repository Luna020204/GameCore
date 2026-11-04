package com.ourserver.gamecore.identity;

import com.ourserver.gamecore.database.DatabaseException;
import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import com.ourserver.gamecore.identity.PlayerAccountService.LoginRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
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

    // --- login participants ---
    // Participants only record what they see: an assertion failing on the database thread is an
    // Error, which would fail the whole manager. The checks run on the test thread afterwards.

    @Test
    void participantSeesANewAccountOnTheLoginsConnection() throws Exception {
        List<Call> calls = new CopyOnWriteArrayList<>();
        AtomicInteger rowsVisible = new AtomicInteger(-1);
        AtomicBoolean onDatabaseThread = new AtomicBoolean();
        PlayerAccountService service = withParticipants((connection, account, newAccount) -> {
            calls.add(new Call(account, newAccount));
            rowsVisible.set(playersIn(connection, account.id()));
            onDatabaseThread.set(database.isDatabaseThread());
        });
        clock.set(2_000);

        LoginRecord record = await(service.recordLogin(STEVE, "Steve"));

        PlayerAccount expected = new PlayerAccount(STEVE, "Steve", 2_000, 2_000);
        assertEquals(List.of(new Call(expected, true)), calls);
        assertEquals(1, rowsVisible.get(), "the uncommitted account is visible on the same connection");
        assertTrue(onDatabaseThread.get());
        assertEquals(new LoginRecord(expected, true), record);
        assertEquals(Optional.of(expected), await(service.find(STEVE)), "committed after the participant");
    }

    @Test
    void participantSeesAnExistingAccountAsUpdatedByThisLogin() throws Exception {
        List<Call> calls = new CopyOnWriteArrayList<>();
        PlayerAccountService service = withParticipants(
                (connection, account, newAccount) -> calls.add(new Call(account, newAccount)));
        await(accounts.recordLogin(STEVE, "Steve"));

        clock.set(5_000);
        LoginRecord renamed = await(service.recordLogin(STEVE, "NotSteve"));
        clock.set(3_000); // the clock stepped back: last seen must not
        LoginRecord earlier = await(service.recordLogin(STEVE, "Older"));

        PlayerAccount updated = new PlayerAccount(STEVE, "NotSteve", 1_000, 5_000);
        assertEquals(List.of(new Call(updated, false), new Call(updated, false)), calls);
        assertEquals(updated, renamed.account());
        assertEquals(updated, earlier.account());
        assertEquals(1, rowCount());
    }

    @Test
    void participantsRunOnceEachInListOrderWithTheSameAccount() throws Exception {
        List<String> order = new CopyOnWriteArrayList<>();
        List<Call> calls = new CopyOnWriteArrayList<>();
        PlayerAccountService service = withParticipants(
                recording("A", order, calls), recording("B", order, calls), recording("C", order, calls));

        await(service.recordLogin(STEVE, "Steve"));

        assertEquals(List.of("A", "B", "C"), order);
        Call expected = new Call(new PlayerAccount(STEVE, "Steve", 1_000, 1_000), true);
        assertEquals(List.of(expected, expected, expected), calls);
        assertEquals(1, rowCount());
    }

    @Test
    void sqlExceptionFromAParticipantRollsBackANewAccount() throws Exception {
        SQLException boom = new SQLException("participant failed (test)");

        Throwable failure = failureOf(withParticipants((connection, account, newAccount) -> {
            throw boom;
        }).recordLogin(STEVE, "Steve"));

        assertInstanceOf(DatabaseException.class, failure);
        assertSame(boom, failure.getCause());
        assertEquals(0, rowCount());
        // Only this login failed: the manager still works and the next try records the account.
        assertFalse(database.isFailed());
        assertTrue(await(accounts.recordLogin(STEVE, "Steve")).newAccount());
    }

    @Test
    void runtimeExceptionFromAParticipantRollsBackANewAccount() throws Exception {
        IllegalStateException boom = new IllegalStateException("participant failed (test)");

        Throwable failure = failureOf(withParticipants((connection, account, newAccount) -> {
            throw boom;
        }).recordLogin(STEVE, "Steve"));

        assertSame(boom, failure);
        assertEquals(0, rowCount());
        assertFalse(database.isFailed());
    }

    @Test
    void failingParticipantLeavesAnExistingAccountAsItWas() throws Exception {
        await(accounts.recordLogin(STEVE, "Steve"));
        clock.set(5_000);
        LoginParticipant[] failing = {
                (connection, account, newAccount) -> {
                    throw new SQLException("participant failed (test)");
                },
                (connection, account, newAccount) -> {
                    throw new IllegalStateException("participant failed (test)");
                }
        };

        for (LoginParticipant participant : failing) {
            failureOf(withParticipants(participant).recordLogin(STEVE, "NotSteve"));

            assertEquals(Optional.of(new PlayerAccount(STEVE, "Steve", 1_000, 1_000)), await(accounts.find(STEVE)));
            assertEquals(1, rowCount());
        }
    }

    @Test
    void failingParticipantUndoesEarlierParticipantsAndStopsLaterOnes() throws Exception {
        await(database.submit(c -> {
            try (PreparedStatement create = c.prepareStatement("CREATE TABLE participant_writes (owner TEXT NOT NULL)")) {
                create.execute();
            }
            return null;
        }));
        AtomicInteger laterCalls = new AtomicInteger();
        PlayerAccountService service = withParticipants(
                (connection, account, newAccount) -> {
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO participant_writes VALUES (?)")) {
                        insert.setString(1, account.id().toString());
                        insert.executeUpdate();
                    }
                },
                (connection, account, newAccount) -> {
                    throw new SQLException("participant failed (test)");
                },
                (connection, account, newAccount) -> laterCalls.incrementAndGet());

        failureOf(service.recordLogin(STEVE, "Steve"));

        assertEquals(0, laterCalls.get());
        assertEquals(0, rowCount());
        int writes = await(database.submit(c -> {
            try (PreparedStatement statement = c.prepareStatement("SELECT count(*) FROM participant_writes");
                 ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }));
        assertEquals(0, writes, "the first participant's write was rolled back too");
    }

    @Test
    void participantCannotEndTheLoginTransaction() throws Exception {
        Throwable failure = failureOf(withParticipants(
                (connection, account, newAccount) -> connection.commit()).recordLogin(STEVE, "Steve"));

        assertInstanceOf(IllegalStateException.class, failure);
        assertEquals(0, rowCount());
    }

    @Test
    void bothLoginWorkFuturesReportAFailingParticipant() throws Exception {
        PlayerAccountService.LoginWork work = withParticipants((connection, account, newAccount) -> {
            throw new IllegalStateException("participant failed (test)");
        }).startLogin(STEVE, "Steve");

        assertInstanceOf(IllegalStateException.class, failureOf(work.result()));
        assertInstanceOf(IllegalStateException.class, failureOf(work.finished()));
    }

    @Test
    void invalidNameNeverReachesParticipants() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        PlayerAccountService service = withParticipants((connection, account, newAccount) -> calls.incrementAndGet());

        assertInstanceOf(IllegalArgumentException.class, failureOf(service.recordLogin(STEVE, " ")));

        assertEquals(0, calls.get());
    }

    @Test
    void participantListMustHaveNoNulls() {
        assertThrows(NullPointerException.class, () -> new PlayerAccountService(database, clock, null));
        assertThrows(NullPointerException.class,
                () -> new PlayerAccountService(database, clock, Arrays.asList((LoginParticipant) null)));
    }

    @Test
    void participantListIsCopiedWhenTheServiceIsBuilt() throws Exception {
        AtomicInteger original = new AtomicInteger();
        AtomicInteger added = new AtomicInteger();
        List<LoginParticipant> participants = new ArrayList<>();
        participants.add((connection, account, newAccount) -> original.incrementAndGet());
        PlayerAccountService service = new PlayerAccountService(database, clock, participants);

        participants.clear();
        participants.add((connection, account, newAccount) -> added.incrementAndGet());
        await(service.recordLogin(STEVE, "Steve"));

        assertEquals(1, original.get());
        assertEquals(0, added.get());
    }

    @Test
    void emptyParticipantListRecordsLoginsAsUsual() throws Exception {
        PlayerAccountService service = new PlayerAccountService(database, clock, List.of());

        assertTrue(await(service.recordLogin(STEVE, "Steve")).newAccount());
        assertFalse(await(service.recordLogin(STEVE, "Steve")).newAccount());
        assertEquals(1, rowCount());
    }

    // --- helpers ---

    private PlayerAccountService withParticipants(LoginParticipant... participants) {
        return new PlayerAccountService(database, clock, List.of(participants));
    }

    private static LoginParticipant recording(String name, List<String> order, List<Call> calls) {
        return (connection, account, newAccount) -> {
            order.add(name);
            calls.add(new Call(account, newAccount));
        };
    }

    private static int playersIn(Connection connection, UUID id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT count(*) FROM players WHERE player_uuid = ?")) {
            statement.setString(1, id.toString());
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }
    }

    /** What one participant call received. */
    private record Call(PlayerAccount account, boolean newAccount) {
    }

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
