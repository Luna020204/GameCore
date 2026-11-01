package com.ourserver.gamecore;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.ourserver.gamecore.economy.AuditReport;
import com.ourserver.gamecore.economy.EconomySettings;
import com.ourserver.gamecore.economy.LedgerAudit;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.identity.IdentitySettings;
import com.ourserver.gamecore.identity.PlayerAccount;
import com.ourserver.gamecore.identity.PlayerLoginHandler;
import com.ourserver.gamecore.identity.PlayerLoginListener;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The login path as {@link GameCoreServices#start} wires it, on a temporary SQLite file: handler,
 * accounts, wallet participant, provisioner and ledger together. No Paper server runs here, so the
 * Paper login events themselves are out of scope; those are covered by PlayerLoginListenerTest and
 * by hand on a test server.
 *
 * <p>Concurrency and timeouts are forced with a hold on the database thread instead of timing: login
 * work queues behind the hold, and is released only when the test says so. Login threads are virtual
 * threads, as on Paper's configuration phase.
 */
@Timeout(120)
class GameCoreEconomyLoginTest {

    private static final long WAIT_SECONDS = 30;
    private static final int PATIENT_SECONDS = 30;
    private static final int IMPATIENT_SECONDS = 1;
    private static final long GRANT = 10_000;
    private static final long T0 = Instant.parse("2026-11-01T12:00:00Z").toEpochMilli();
    private static final UUID STEVE = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final String STEVE_GRANT_ID = "sys:wallet-init:" + STEVE;

    private static final String NEW_ACCOUNT = "New player account: ";
    private static final String REFUSED_TIMEOUT = "did not finish within";
    private static final String REFUSED_NO_PERMIT = "account records are already waiting";
    private static final String REFUSED_RECORD_FAILED = "the account could not be recorded";

    @TempDir
    Path dataFolder;

    private final TestClock clock = new TestClock(T0);
    private final List<String> logged = new CopyOnWriteArrayList<>();
    private final Logger logger = capturingLogger(logged);
    private final List<GameCoreServices> started = new ArrayList<>();

    @AfterEach
    void closeEverything() {
        started.reversed().forEach(services -> services.close(logger));
    }

    // --- first login ---

    @Test
    void aFirstLoginStoresOneAccountOneWalletAndOneGrantThatAddUp() throws Exception {
        GameCoreServices services = start(GRANT, PATIENT_SECONDS);

        assertEquals(Optional.empty(), login(services));

        PlayerAccount account = await(services.accounts().find(STEVE)).orElseThrow();
        assertEquals(new PlayerAccount(STEVE, "Steve", T0, T0), account);
        assertEquals(List.of(STEVE.toString(), "10000", str(T0), str(T0)),
                row(services, "SELECT player_uuid, balance_minor, created_at, updated_at FROM wallets"));
        assertOneAccountWalletAndGrant(services);
        assertEquals(List.of(str(T0)), row(services, "SELECT created_at FROM ledger_entries"));
        assertEquals(1, logCount(NEW_ACCOUNT));
        assertEquals(0, logCount("Refused login"));
    }

    @Test
    void anAccountWithoutAWalletGetsItsWalletAndOneGrantAtItsNextLogin() throws Exception {
        GameCoreServices services = start(GRANT, PATIENT_SECONDS);
        insertAccountWithoutAWallet(services);
        clock.advance(60_000);

        assertEquals(Optional.empty(), login(services));
        assertEquals(Optional.empty(), login(services));

        assertEquals(new PlayerAccount(STEVE, "Steve", T0, T0 + 60_000), await(services.accounts().find(STEVE)).orElseThrow());
        assertEquals(List.of(str(T0 + 60_000)), row(services, "SELECT created_at FROM wallets"));
        assertOneAccountWalletAndGrant(services);
        assertEquals(0, logCount(NEW_ACCOUNT), "the account is not new, only its wallet");
    }

    // --- the listener on started services, with a stand-in for Paper's connection ---

    @Test
    void theListenerLeavesAPlayerConnectedOnceTheirAccountWalletAndGrantAreStored() throws Exception {
        GameCoreServices services = start(GRANT, PATIENT_SECONDS);
        List<Component> disconnects = new ArrayList<>();

        new PlayerLoginListener(services.loginHandler()).onConnectionConfigure(configureEvent(disconnects));

        assertEquals(List.of(), disconnects);
        assertOneAccountWalletAndGrant(services);
    }

    @Test
    void theListenerDisconnectsAPlayerWhoseWalletCannotBeStoredAndNothingStays() throws Exception {
        GameCoreServices services = start(GRANT, PATIENT_SECONDS);
        createFailingTrigger(services, "ledger_entries");
        List<Component> disconnects = new ArrayList<>();

        new PlayerLoginListener(services.loginHandler()).onConnectionConfigure(configureEvent(disconnects));

        assertEquals(1, disconnects.size());
        assertEquals(1, logCount(REFUSED_RECORD_FAILED));
        assertEquals(0, count(services, "SELECT count(*) FROM players"));
        assertEquals(0, count(services, "SELECT count(*) FROM wallets"));
        assertEquals(0, count(services, "SELECT count(*) FROM ledger_entries"));
        assertHealthy(services, 0, 0, 0);
    }

    // --- simultaneous logins ---

    @Test
    void twentySimultaneousLoginsOfOnePlayerMakeOneAccountOneWalletAndOneGrant() throws Exception {
        GameCoreServices services = start(GRANT, PATIENT_SECONDS);
        Queue<Optional<Component>> results = new ConcurrentLinkedQueue<>();
        List<Thread> logins = new ArrayList<>();

        try (DatabaseHold hold = DatabaseHold.on(services)) {
            logins.addAll(startLogins(services, 20, results));
            awaitTrue(() -> logins.stream().allMatch(GameCoreEconomyLoginTest::waitingInAdmit));
        }
        joinAll(logins);
        drainQueuedWork(services);

        assertEquals(20, results.size());
        assertOnlyRefusalsAre(results, REFUSED_TIMEOUT);
        assertAtMostOneNewAccountLog();
        logger.info("20 simultaneous logins: " + allowed(results) + " allowed, " + refused(results) + " refused");
        assertOneAccountWalletAndGrant(services);
    }

    @Test
    void theThirtyThirdSimultaneousLoginIsRefusedAtOnceWithoutChangingTheGrant() throws Exception {
        GameCoreServices services = start(GRANT, PATIENT_SECONDS);
        int limit = PlayerLoginHandler.MAX_PENDING_WORK;
        Queue<Optional<Component>> results = new ConcurrentLinkedQueue<>();
        List<Thread> logins = new ArrayList<>();

        try (DatabaseHold hold = DatabaseHold.on(services)) {
            logins.addAll(startLogins(services, limit, results));
            awaitTrue(() -> logins.stream().allMatch(GameCoreEconomyLoginTest::waitingInAdmit));

            // Every permit is held by work queued behind the hold, so this one has none to take.
            assertTrue(login(services).isPresent());
            assertEquals(1, logCount(REFUSED_NO_PERMIT));
        }
        joinAll(logins);
        drainQueuedWork(services);

        assertEquals(limit, results.size());
        assertEquals(1, logCount(REFUSED_NO_PERMIT), "the logins that had a permit must not be refused for one");
        assertOnlyRefusalsAre(results, REFUSED_TIMEOUT);
        assertAtMostOneNewAccountLog();
        assertOneAccountWalletAndGrant(services);
    }

    // --- restart ---

    @Test
    void aRestartWithAnotherStartingBalanceKeepsTheBalanceAndPaysNothingMore() throws Exception {
        GameCoreServices first = start(GRANT, PATIENT_SECONDS);
        assertEquals(Optional.empty(), login(first));
        assertOneAccountWalletAndGrant(first);
        first.close(logger);
        // SQLite removes this file when the last connection to the database closes.
        assertFalse(Files.exists(dataFolder.resolve("gamecore.db-wal")), "the database must be closed");

        clock.advance(60_000);
        GameCoreServices second = start(99_999, PATIENT_SECONDS);
        assertEquals(Optional.empty(), second.loginHandler()
                .admit(AsyncPlayerPreLoginEvent.Result.ALLOWED, STEVE, "Stephen"));

        assertEquals(new PlayerAccount(STEVE, "Stephen", T0, T0 + 60_000),
                await(second.accounts().find(STEVE)).orElseThrow());
        // The wallet was not touched: neither its balance nor its update time moved.
        assertEquals(List.of("10000", str(T0), str(T0)),
                row(second, "SELECT balance_minor, created_at, updated_at FROM wallets"));
        assertOneAccountWalletAndGrant(second);
        assertEquals(List.of(str(T0)), row(second, "SELECT created_at FROM ledger_entries"));
        assertEquals(1, logCount(NEW_ACCOUNT), "only the first login creates an account");
    }

    // --- failure and rollback ---

    @Test
    void aWalletInsertThatFailsRollsTheNewAccountBackAndARetryPaysOnce() throws Exception {
        assertFailureRollsBackAndARetryPaysOnce("wallets");
    }

    // The latest possible failure: the account and wallet are written and credited by now.
    @Test
    void aGrantInsertThatFailsRollsBackAccountWalletAndCreditAndARetryPaysOnce() throws Exception {
        assertFailureRollsBackAndARetryPaysOnce("ledger_entries");
    }

    private void assertFailureRollsBackAndARetryPaysOnce(String failingTable) throws Exception {
        GameCoreServices services = start(GRANT, PATIENT_SECONDS);
        createFailingTrigger(services, failingTable);

        assertTrue(login(services).isPresent(), "the login must be refused");

        assertEquals(1, logCount(REFUSED_RECORD_FAILED));
        assertEquals(0, logCount(NEW_ACCOUNT), "a refused login must not look like a created account");
        assertEquals(Optional.empty(), await(services.accounts().find(STEVE)));
        assertEquals(Optional.empty(), await(services.wallets().wallet(STEVE)));
        assertEquals(0, count(services, "SELECT count(*) FROM players"));
        assertEquals(0, count(services, "SELECT count(*) FROM wallets"));
        assertEquals(0, count(services, "SELECT count(*) FROM ledger_entries"));
        assertHealthy(services, 0, 0, 0);

        // The failure belonged to this login: the services stay up and the next one succeeds.
        dropFailingTrigger(services);
        assertEquals(Optional.empty(), login(services));
        assertOneAccountWalletAndGrant(services);
    }

    @Test
    void aFailureOnAnExistingAccountRollsItsLoginUpdateBack() throws Exception {
        GameCoreServices services = start(GRANT, PATIENT_SECONDS);
        insertAccountWithoutAWallet(services);
        createFailingTrigger(services, "wallets");
        clock.advance(60_000);

        assertTrue(services.loginHandler()
                .admit(AsyncPlayerPreLoginEvent.Result.ALLOWED, STEVE, "Stephen").isPresent());

        assertEquals(new PlayerAccount(STEVE, "Steve", T0, T0), await(services.accounts().find(STEVE)).orElseThrow(),
                "the name and last-seen update of the refused login must be rolled back");
        assertEquals(0, count(services, "SELECT count(*) FROM wallets"));
        assertEquals(0, count(services, "SELECT count(*) FROM ledger_entries"));
        assertFalse(services.database().isFailed());
    }

    // --- timeouts and late commits ---

    @Test
    void aTimedOutLoginIsRefusedYetItsWorkCommitsLaterAsAWholeAndALaterLoginPaysNothing() throws Exception {
        GameCoreServices impatient = start(GRANT, IMPATIENT_SECONDS);

        try (DatabaseHold hold = DatabaseHold.on(impatient)) {
            assertTrue(login(impatient).isPresent());

            assertEquals(1, logCount(REFUSED_TIMEOUT));
            assertEquals(1, logCount("may still complete later"));
            // Refused, and nothing is stored yet: the work has not started.
            assertEquals(0, countInFile("SELECT count(*) FROM players"));
        }
        drainQueuedWork(impatient);

        // The player was told no, but the work was never cancelled: it committed, all of it.
        assertOneAccountWalletAndGrant(impatient);
        assertEquals(0, logCount(NEW_ACCOUNT), "the refused login stopped waiting before it could log this");
        impatient.close(logger);

        clock.advance(60_000);
        GameCoreServices patient = start(99_999, PATIENT_SECONDS);
        assertEquals(Optional.empty(), login(patient));

        assertEquals(new PlayerAccount(STEVE, "Steve", T0, T0 + 60_000),
                await(patient.accounts().find(STEVE)).orElseThrow());
        assertOneAccountWalletAndGrant(patient);
        assertEquals(0, logCount(NEW_ACCOUNT), "the account already exists");
    }

    @Test
    void aTimedOutLoginWhoseLateWorkFailsLeavesNothingAndALaterLoginPaysOnce() throws Exception {
        GameCoreServices impatient = start(GRANT, IMPATIENT_SECONDS);
        createFailingTrigger(impatient, "ledger_entries");

        try (DatabaseHold hold = DatabaseHold.on(impatient)) {
            assertTrue(login(impatient).isPresent());
            assertEquals(1, logCount(REFUSED_TIMEOUT));
        }
        drainQueuedWork(impatient);

        assertEquals(0, count(impatient, "SELECT count(*) FROM players"));
        assertEquals(0, count(impatient, "SELECT count(*) FROM wallets"));
        assertEquals(0, count(impatient, "SELECT count(*) FROM ledger_entries"));
        assertFalse(impatient.database().isFailed());
        dropFailingTrigger(impatient);
        impatient.close(logger);

        GameCoreServices patient = start(GRANT, PATIENT_SECONDS);
        assertEquals(Optional.empty(), login(patient));
        assertOneAccountWalletAndGrant(patient);
    }

    @Test
    void aRetryWhileTheTimedOutWorkIsStillQueuedStillPaysOnce() throws Exception {
        GameCoreServices services = start(GRANT, IMPATIENT_SECONDS);
        Queue<Optional<Component>> retried = new ConcurrentLinkedQueue<>();
        List<Thread> retry = new ArrayList<>();

        try (DatabaseHold hold = DatabaseHold.on(services)) {
            assertTrue(login(services).isPresent());
            clock.advance(1_000);
            retry.addAll(startLogins(services, 1, retried));
            // Whether the retry is still waiting at release or has timed out too is left open.
            awaitTrue(() -> retry.stream().allMatch(t -> waitingInAdmit(t) || !t.isAlive()));
        }
        joinAll(retry);
        drainQueuedWork(services);

        assertEquals(1, retried.size());
        assertEquals(0, logCount(REFUSED_RECORD_FAILED));
        assertEquals(1 + refused(retried), logCount(REFUSED_TIMEOUT));
        assertEquals(new PlayerAccount(STEVE, "Steve", T0, T0 + 1_000), await(services.accounts().find(STEVE)).orElseThrow());
        assertOneAccountWalletAndGrant(services);
    }

    // --- checks ---

    // The state one player's first login must leave, however many logins it took to get there.
    private void assertOneAccountWalletAndGrant(GameCoreServices services) throws Exception {
        assertEquals(1, count(services, "SELECT count(*) FROM players"));
        assertEquals(1, count(services, "SELECT count(*) FROM wallets"));
        assertEquals(1, count(services, "SELECT count(*) FROM ledger_entries"));
        assertEquals(1, count(services, "SELECT count(*) FROM players p JOIN wallets w ON w.player_uuid = p.player_uuid"
                + " WHERE p.player_uuid = '" + STEVE + "'"));
        assertEquals(Arrays.asList(STEVE_GRANT_ID, "MINT", null, STEVE.toString(), "10000", "wallet.initial", null, "10000"),
                row(services, "SELECT transaction_id, type, from_uuid, to_uuid, amount_minor, reason,"
                        + " from_balance_after, to_balance_after FROM ledger_entries"));
        assertEquals(Money.ofMinor(GRANT), await(services.wallets().wallet(STEVE)).orElseThrow().balance());
        assertHealthy(services, 1, 1, GRANT);
    }

    // The audit runs through the database queue, so it is awaited here on the test thread.
    private static void assertHealthy(GameCoreServices services, long wallets, long grants, long supplyMinor)
            throws Exception {
        AuditReport report = await(new LedgerAudit(services.database()).run());
        assertEquals(AuditReport.Result.PASS, report.result(), report.toString());
        assertEquals(wallets, report.walletCount());
        assertEquals(grants, report.entryCount());
        assertEquals(grants, report.initialGrants().count());
        assertEquals(OptionalLong.of(supplyMinor), report.supply().walletTotalMinor());
        assertEquals(OptionalLong.of(supplyMinor), report.supply().ledgerSupplyMinor());
        assertEquals(List.of("ok"), row(services, "PRAGMA integrity_check"));
        assertEquals(List.of(), row(services, "PRAGMA foreign_key_check"));
        assertFalse(services.database().isFailed());
    }

    // A refusal is not a failure in itself under load, but it must be for the expected reason.
    private void assertOnlyRefusalsAre(Queue<Optional<Component>> results, String allowedReason) {
        assertEquals(0, logCount(REFUSED_RECORD_FAILED));
        assertEquals(refused(results), logCount(allowedReason), "every refused login must have logged why: " + logged);
    }

    private void assertAtMostOneNewAccountLog() {
        long newAccounts = logCount(NEW_ACCOUNT);
        assertTrue(newAccounts <= 1, "new account logged " + newAccounts + " times");
        // Zero only if the very login that created the account gave up waiting first.
        if (logCount(REFUSED_TIMEOUT) == 0) {
            assertEquals(1, newAccounts);
        }
    }

    private long logCount(String text) {
        return logged.stream().filter(message -> message.contains(text)).count();
    }

    private static long allowed(Queue<Optional<Component>> results) {
        return results.stream().filter(Optional::isEmpty).count();
    }

    private static long refused(Queue<Optional<Component>> results) {
        return results.size() - allowed(results);
    }

    // --- helpers ---

    private GameCoreServices start(long startingBalanceMinor, int loginTimeoutSeconds) throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.setDefaults(bundledConfig());
        config.set(EconomySettings.STARTING_BALANCE_KEY, startingBalanceMinor);
        config.set(IdentitySettings.LOGIN_TIMEOUT_KEY, loginTimeoutSeconds);
        GameCoreServices services = GameCoreServices.start(dataFolder, config, logger, clock);
        started.add(services);
        return services;
    }

    private static Optional<Component> login(GameCoreServices services) {
        return services.loginHandler().admit(AsyncPlayerPreLoginEvent.Result.ALLOWED, STEVE, "Steve");
    }

    // An account from before wallets existed.
    private static void insertAccountWithoutAWallet(GameCoreServices services) throws Exception {
        await(services.database().submit(c -> {
            try (PreparedStatement insert = c.prepareStatement("INSERT INTO players"
                    + " (player_uuid, last_known_name, first_seen_at, last_seen_at) VALUES (?, 'Steve', ?, ?)")) {
                insert.setString(1, STEVE.toString());
                insert.setLong(2, T0);
                insert.setLong(3, T0);
                insert.executeUpdate();
            }
            return null;
        }));
    }

    // Paper's connection and profile are interfaces; this answers only what the listener asks.
    private static AsyncPlayerConnectionConfigureEvent configureEvent(List<Component> disconnects) {
        PlayerProfile profile = (PlayerProfile) Proxy.newProxyInstance(PlayerProfile.class.getClassLoader(),
                new Class<?>[] {PlayerProfile.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> STEVE;
                    case "getName" -> "Steve";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return new AsyncPlayerConnectionConfigureEvent((PlayerConfigurationConnection) Proxy.newProxyInstance(
                PlayerConfigurationConnection.class.getClassLoader(), new Class<?>[] {PlayerConfigurationConnection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isConnected" -> true;
                    case "getProfile" -> profile;
                    case "disconnect" -> {
                        disconnects.add((Component) args[0]);
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                }));
    }

    private static List<Thread> startLogins(GameCoreServices services, int count, Queue<Optional<Component>> results) {
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            threads.add(Thread.ofVirtual().name("login-" + i).start(() -> results.add(login(services))));
        }
        return threads;
    }

    // True once the thread's work is queued: admit() parks with a time limit only to wait for it.
    private static boolean waitingInAdmit(Thread thread) {
        return thread.getState() == Thread.State.TIMED_WAITING && Arrays.stream(thread.getStackTrace())
                .anyMatch(frame -> frame.getClassName().equals(PlayerLoginHandler.class.getName())
                        && frame.getMethodName().equals("admit"));
    }

    private static void joinAll(List<Thread> threads) throws InterruptedException {
        for (Thread thread : threads) {
            assertTrue(thread.join(Duration.ofSeconds(WAIT_SECONDS)), thread + " did not finish");
        }
    }

    // The database queue is first in, first out, so this returns after all work queued before it.
    private static void drainQueuedWork(GameCoreServices services) throws Exception {
        await(services.database().submit(c -> null));
    }

    private static void createFailingTrigger(GameCoreServices services, String table) throws Exception {
        update(services, "CREATE TRIGGER test_insert_fails BEFORE INSERT ON " + table
                + " BEGIN SELECT RAISE(ABORT, 'insert fails (test)'); END");
    }

    private static void dropFailingTrigger(GameCoreServices services) throws Exception {
        update(services, "DROP TRIGGER test_insert_fails");
    }

    private static void update(GameCoreServices services, String sql) throws Exception {
        await(services.database().submit(c -> {
            try (PreparedStatement statement = c.prepareStatement(sql)) {
                statement.execute();
            }
            return null;
        }));
    }

    private static int count(GameCoreServices services, String sql) throws Exception {
        return Integer.parseInt(row(services, sql).getFirst());
    }

    // Reads straight from the file, for use while the database thread is held.
    private int countInFile(String sql) throws Exception {
        try (Connection direct = DriverManager.getConnection("jdbc:sqlite:" + dataFolder.resolve("gamecore.db"));
             PreparedStatement statement = direct.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getInt(1);
        }
    }

    // The first row as text, with SQL NULL as null, or an empty list if there is no row.
    private static List<String> row(GameCoreServices services, String sql) throws Exception {
        return await(services.database().submit(c -> {
            try (PreparedStatement statement = c.prepareStatement(sql); ResultSet result = statement.executeQuery()) {
                List<String> values = new ArrayList<>();
                if (result.next()) {
                    for (int i = 1; i <= result.getMetaData().getColumnCount(); i++) {
                        values.add(result.getString(i));
                    }
                }
                return values;
            }
        }));
    }

    private static String str(long value) {
        return String.valueOf(value);
    }

    private static YamlConfiguration bundledConfig() throws Exception {
        try (InputStream in = GameCoreEconomyLoginTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            assertTrue(in != null, "config.yml must be on the classpath");
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    private static Logger capturingLogger(List<String> messages) {
        Logger logger = Logger.getAnonymousLogger();
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                messages.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return logger;
    }

    private static void awaitTrue(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "condition not met in time");
            Thread.sleep(5);
        }
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Keeps the database thread busy until closed, so work queues up behind it. The wait is bounded,
     * so a test that fails before closing cannot leave the thread stuck.
     */
    private static final class DatabaseHold implements AutoCloseable {

        private final CountDownLatch release = new CountDownLatch(1);
        private final CompletableFuture<Object> work;

        private DatabaseHold(GameCoreServices services) throws Exception {
            CountDownLatch holding = new CountDownLatch(1);
            work = services.database().submit(c -> {
                holding.countDown();
                try {
                    release.await(WAIT_SECONDS, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            });
            assertTrue(holding.await(WAIT_SECONDS, TimeUnit.SECONDS), "the database thread never started the hold");
        }

        static DatabaseHold on(GameCoreServices services) throws Exception {
            return new DatabaseHold(services);
        }

        @Override
        public void close() throws Exception {
            release.countDown();
            await(work);
        }
    }

    private static final class TestClock extends Clock {

        private final AtomicLong millis;

        TestClock(long millis) {
            this.millis = new AtomicLong(millis);
        }

        void advance(long by) {
            millis.addAndGet(by);
        }

        @Override
        public long millis() {
            return millis.get();
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
