package com.ourserver.gamecore.identity;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import com.ourserver.gamecore.identity.PlayerAccountService.LoginWork;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The listener with a stand-in for Paper's connection: what it asks of the handler and when it
 * disconnects. No server runs here, so the server's own access checks, and how a real connection
 * reacts to a disconnect during configuration, are not covered.
 */
class PlayerLoginListenerTest {

    private static final Logger LOGGER = Logger.getLogger(PlayerLoginListenerTest.class.getName());
    private static final long WAIT_SECONDS = 30;
    private static final Duration LONG = Duration.ofSeconds(WAIT_SECONDS);
    private static final Duration SHORT = Duration.ofMillis(50);
    private static final UUID STEVE = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

    @TempDir
    Path tempDir;

    private DatabaseManager database;
    private PlayerAccountService accounts;

    @BeforeEach
    void open() throws Exception {
        database = new DatabaseManager(tempDir.resolve("gamecore.db"), LOGGER);
        await(database.open());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(database));
        accounts = new PlayerAccountService(database, Clock.systemUTC());
    }

    @AfterEach
    void close() {
        database.close();
    }

    // --- the login goes ahead ---

    @Test
    void aConnectedPlayerIsRecordedAndStaysConnected() throws Exception {
        FakeConnection connection = new FakeConnection(STEVE, "Steve");

        listener(new PlayerLoginHandler(accounts, LONG, LOGGER)).onConnectionConfigure(connection.event());

        assertEquals(List.of(), connection.disconnects);
        assertEquals("Steve", await(accounts.find(STEVE)).orElseThrow().lastKnownName());
    }

    @Test
    void theProfilesIdAndNameReachTheLoginRecord() {
        List<String> started = new ArrayList<>();
        FakeConnection connection = new FakeConnection(STEVE, "Steve");

        listener(handlerStarting((id, name) -> {
            started.add(id + " " + name);
            return recorded(id, name);
        }, LONG)).onConnectionConfigure(connection.event());

        assertEquals(List.of(STEVE + " Steve"), started);
        assertEquals(List.of(), connection.disconnects);
    }

    // --- nothing to do ---

    @Test
    void aConnectionAlreadyGoneStartsNoLoginAndIsNotDisconnectedAgain() {
        AtomicInteger starts = new AtomicInteger();
        FakeConnection connection = new FakeConnection(STEVE, "Steve");
        connection.connected = () -> false;

        listener(countingHandler(starts)).onConnectionConfigure(connection.event());

        assertEquals(0, starts.get());
        assertEquals(List.of(), connection.disconnects);
    }

    // --- refused ---

    @Test
    void aProfileWithoutAnIdIsDisconnectedWithoutALogin() {
        AtomicInteger starts = new AtomicInteger();
        FakeConnection connection = new FakeConnection(null, "Steve");

        assertThrows(IllegalStateException.class,
                () -> listener(countingHandler(starts)).onConnectionConfigure(connection.event()));

        assertEquals(0, starts.get());
        assertEquals(List.of(PlayerLoginHandler.REFUSED), connection.disconnects);
    }

    @Test
    void aProfileWithoutANameIsDisconnectedWithoutALogin() {
        AtomicInteger starts = new AtomicInteger();
        FakeConnection connection = new FakeConnection(STEVE, null);

        assertThrows(IllegalStateException.class,
                () -> listener(countingHandler(starts)).onConnectionConfigure(connection.event()));

        assertEquals(0, starts.get());
        assertEquals(List.of(PlayerLoginHandler.REFUSED), connection.disconnects);
    }

    @Test
    void anInvalidNameIsRefusedByTheHandlerAndDisconnected() throws Exception {
        FakeConnection connection = new FakeConnection(STEVE, " ");

        listener(new PlayerLoginHandler(accounts, LONG, LOGGER)).onConnectionConfigure(connection.event());

        assertEquals(List.of(PlayerLoginHandler.REFUSED), connection.disconnects);
        assertEquals(Optional.empty(), await(accounts.find(STEVE)));
    }

    @Test
    void aRefusalFromTheHandlerDisconnectsWithItsMessage() {
        FakeConnection connection = new FakeConnection(STEVE, "Steve");

        listener(handlerStarting((id, name) -> finished(CompletableFuture.failedFuture(
                new IllegalStateException("refused (test)"))), LONG)).onConnectionConfigure(connection.event());

        assertEquals(List.of(PlayerLoginHandler.REFUSED), connection.disconnects);
    }

    @Test
    void aFailedDatabaseDisconnects() {
        database.close();
        FakeConnection connection = new FakeConnection(STEVE, "Steve");

        listener(new PlayerLoginHandler(accounts, LONG, LOGGER)).onConnectionConfigure(connection.event());

        assertEquals(List.of(PlayerLoginHandler.REFUSED), connection.disconnects);
    }

    @Test
    void aFailingLoginParticipantDisconnectsAndStoresNoAccount() throws Exception {
        PlayerAccountService failing = new PlayerAccountService(database, Clock.systemUTC(),
                List.of((c, account, newAccount) -> {
                    throw new SQLException("participant failed (test)");
                }));
        FakeConnection connection = new FakeConnection(STEVE, "Steve");

        listener(new PlayerLoginHandler(failing, LONG, LOGGER)).onConnectionConfigure(connection.event());

        assertEquals(List.of(PlayerLoginHandler.REFUSED), connection.disconnects);
        assertEquals(Optional.empty(), await(accounts.find(STEVE)));
    }

    @Test
    void aLoginThatTimesOutDisconnectsAndStartsNoMoreWork() {
        AtomicInteger starts = new AtomicInteger();
        FakeConnection connection = new FakeConnection(STEVE, "Steve");

        // The work never ends, as with a stalled database. Whether it commits later is the login
        // flow's own concern (PlayerLoginHandlerTest).
        listener(handlerStarting((id, name) -> {
            starts.incrementAndGet();
            return finished(new CompletableFuture<>());
        }, SHORT)).onConnectionConfigure(connection.event());

        assertEquals(1, starts.get());
        assertEquals(List.of(PlayerLoginHandler.REFUSED), connection.disconnects);
    }

    @Test
    void aConnectionLostDuringTheLoginIsNotDisconnectedAgain() {
        // Connected when the listener looks first, gone by the time the handler refuses.
        AtomicInteger checks = new AtomicInteger();
        FakeConnection connection = new FakeConnection(STEVE, "Steve");
        connection.connected = () -> checks.incrementAndGet() == 1;

        listener(handlerStarting((id, name) -> finished(CompletableFuture.failedFuture(
                new IllegalStateException("refused (test)"))), LONG)).onConnectionConfigure(connection.event());

        assertEquals(List.of(), connection.disconnects);
    }

    // --- unexpected failures: never treated as allowed ---

    @Test
    void anUnexpectedFailureDisconnectsAndIsThrownOnForTheServerToLog() {
        IllegalStateException boom = new IllegalStateException("profile failed (test)");
        FakeConnection connection = new FakeConnection(STEVE, "Steve");
        connection.profileFailure = boom;

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> listener(countingHandler(new AtomicInteger())).onConnectionConfigure(connection.event()));

        assertSame(boom, thrown);
        assertEquals(List.of(PlayerLoginHandler.REFUSED), connection.disconnects);
    }

    @Test
    void anErrorAlsoDisconnects() {
        NoClassDefFoundError boom = new NoClassDefFoundError("simulated");
        FakeConnection connection = new FakeConnection(STEVE, "Steve");
        connection.profileFailure = boom;

        assertSame(boom, assertThrows(NoClassDefFoundError.class,
                () -> listener(countingHandler(new AtomicInteger())).onConnectionConfigure(connection.event())));
        assertEquals(List.of(PlayerLoginHandler.REFUSED), connection.disconnects);
    }

    @Test
    void aFailingDisconnectIsNotSwallowed() {
        IllegalStateException disconnectFailed = new IllegalStateException("disconnect failed (test)");
        FakeConnection connection = new FakeConnection(STEVE, "Steve");
        connection.disconnectFailure = disconnectFailed;

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> listener(handlerStarting((id, name) -> finished(CompletableFuture.failedFuture(
                        new IllegalStateException("refused (test)"))), LONG)).onConnectionConfigure(connection.event()));

        assertSame(disconnectFailed, thrown);
    }

    @Test
    void aDisconnectFailingAfterAnUnexpectedFailureIsKeptWithIt() {
        IllegalStateException boom = new IllegalStateException("profile failed (test)");
        IllegalStateException disconnectFailed = new IllegalStateException("disconnect failed (test)");
        FakeConnection connection = new FakeConnection(STEVE, "Steve");
        connection.profileFailure = boom;
        connection.disconnectFailure = disconnectFailed;

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> listener(countingHandler(new AtomicInteger())).onConnectionConfigure(connection.event()));

        assertSame(boom, thrown);
        assertSame(disconnectFailed, thrown.getSuppressed()[0]);
    }

    @Test
    void theHandlerIsRequired() {
        assertThrows(NullPointerException.class, () -> new PlayerLoginListener(null));
    }

    // --- helpers ---

    private static PlayerLoginListener listener(PlayerLoginHandler handler) {
        return new PlayerLoginListener(handler);
    }

    private static PlayerLoginHandler handlerStarting(BiFunction<UUID, String, LoginWork> startLogin, Duration timeout) {
        return new PlayerLoginHandler(startLogin, timeout, LOGGER);
    }

    // Counts login starts; every started login succeeds.
    private static PlayerLoginHandler countingHandler(AtomicInteger starts) {
        return handlerStarting((id, name) -> {
            starts.incrementAndGet();
            return recorded(id, name);
        }, LONG);
    }

    private static LoginWork recorded(UUID id, String name) {
        return finished(CompletableFuture.completedFuture(
                new PlayerAccountService.LoginRecord(PlayerAccount.firstSeen(id, name, 1), true)));
    }

    private static LoginWork finished(CompletableFuture<PlayerAccountService.LoginRecord> work) {
        return new LoginWork(work.copy(), work);
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    /** Paper's connection and profile are interfaces; this answers only what the listener may ask. */
    private static final class FakeConnection {

        final List<Component> disconnects = new ArrayList<>();
        BooleanSupplier connected = () -> true;
        Throwable profileFailure;
        RuntimeException disconnectFailure;
        private final UUID id;
        private final String name;

        FakeConnection(UUID id, String name) {
            this.id = id;
            this.name = name;
        }

        AsyncPlayerConnectionConfigureEvent event() {
            return new AsyncPlayerConnectionConfigureEvent(connection());
        }

        private PlayerConfigurationConnection connection() {
            return (PlayerConfigurationConnection) Proxy.newProxyInstance(
                    PlayerConfigurationConnection.class.getClassLoader(),
                    new Class<?>[] {PlayerConfigurationConnection.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "isConnected" -> connected.getAsBoolean();
                        case "getProfile" -> {
                            if (profileFailure != null) {
                                throw profileFailure;
                            }
                            yield profile();
                        }
                        case "disconnect" -> {
                            if (disconnectFailure != null) {
                                throw disconnectFailure;
                            }
                            disconnects.add((Component) args[0]);
                            yield null;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        private PlayerProfile profile() {
            return (PlayerProfile) Proxy.newProxyInstance(
                    PlayerProfile.class.getClassLoader(),
                    new Class<?>[] {PlayerProfile.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getId" -> id;
                        case "getName" -> name;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }
}
