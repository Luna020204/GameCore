package com.ourserver.gamecore.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import com.ourserver.gamecore.economy.EconomyServices;
import com.ourserver.gamecore.economy.EconomySettings;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.Reason;
import com.ourserver.gamecore.economy.TransactionId;
import com.ourserver.gamecore.economy.WalletResult;
import com.ourserver.gamecore.economy.WalletService;
import com.ourserver.gamecore.identity.PlayerAccount;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Server;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The command through a real Brigadier dispatcher and a real {@link WalletService} on a temporary
 * SQLite file. Paper's plugin, server, scheduler and senders are stand-ins, and the scheduler only
 * queues: the test plays the main thread by running the queue itself. No server runs here, so what
 * a real server passes as the sender under {@code /execute}, and how its scheduler treats a disabled
 * plugin, are taken from Paper's API documentation and need checking on a test server.
 *
 * <p>The wallet service pays a positive starting balance, so a lookup that provisioned a wallet by
 * mistake would show up as a new wallet and a MINT.
 */
@Timeout(60)
class BalanceCommandTest {

    private static final long WAIT_SECONDS = 30;
    private static final long STARTING_BALANCE = 10_000;
    private static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final Reason PAY = Reason.of("test.pay");

    private static final String NO_WALLET = "You don't have a wallet yet.";
    private static final String LOOKUP_FAILED = "Could not read your balance. Please try again in a moment.";
    private static final String PLAYERS_ONLY = "Only players can use this command.";
    private static final String NO_PERMISSION = "You don't have permission to use this command.";
    private static final String STILL_CHECKING = "Still checking your balance.";

    @TempDir
    Path tempDir;

    private final Logger databaseLogger = Logger.getLogger(BalanceCommandTest.class.getName());
    private final CountDownLatch databaseHold = new CountDownLatch(1);
    private final FakeServer server = new FakeServer();
    private final CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
    private final FakeSender alice = new FakeSender(ALICE);
    private final FakeSender bob = new FakeSender(BOB);

    private DatabaseManager database;
    private EconomyServices economy;
    private WalletService wallets;
    private BalanceCommand command;

    @BeforeEach
    void open() throws Exception {
        database = new DatabaseManager(tempDir.resolve("gamecore.db"), databaseLogger);
        await(database.open());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), databaseLogger).migrate(database));
        economy = EconomyServices.create(database, new EconomySettings(STARTING_BALANCE), Clock.systemUTC(), databaseLogger);
        wallets = economy.wallets();
        command = new BalanceCommand(wallets, server.plugin());
        dispatcher.getRoot().addChild(command.build());
        server.online.put(ALICE, alice.player());
        server.online.put(BOB, bob.player());
    }

    @AfterEach
    void close() {
        databaseHold.countDown();
        database.close();
    }

    // --- the balance shown ---

    @ParameterizedTest
    @CsvSource({
            "0, 0.00",
            "5, 0.05",
            "1234, 12.34",
            "10000, 100.00",
            "1000000000000000, 10000000000000.00"
    })
    void theBalanceIsShownInCoins(long minor, String coins) throws Exception {
        addWallet(ALICE, minor);

        assertEquals(1, run(source(alice.player())));
        runMainThreadTask();

        assertEquals(List.of("Your balance: " + coins + " coins"), alice.messages);
    }

    // --- no wallet ---

    @Test
    void aPlayerWithoutAWalletIsToldSoNotShownZero() throws Exception {
        addPlayer(ALICE);

        run(source(alice.player()));
        runMainThreadTask();

        assertEquals(List.of(NO_WALLET), alice.messages);
        assertEquals(0, count("wallets"));
        assertEquals(0, count("ledger_entries"));
    }

    @Test
    void aPlayerWithoutEvenAnAccountGetsNoWalletAndNoAccount() throws Exception {
        run(source(alice.player()));
        runMainThreadTask();

        assertEquals(List.of(NO_WALLET), alice.messages);
        assertEquals(0, count("players"));
        assertEquals(0, count("wallets"));
        assertEquals(0, count("ledger_entries"));
    }

    // --- only reads ---

    @Test
    void lookingAtABalanceChangesNothingInTheDatabase() throws Exception {
        addPlayer(ALICE);
        PlayerAccount account = new PlayerAccount(ALICE, "alice", 1, 1);
        await(database.inTransaction(connection -> {
            economy.loginParticipant().onLogin(connection, account, false);
            return null;
        }));
        assertTrue(await(wallets.mint(TransactionId.of("m1"), ALICE, Money.ofMinor(5), PAY)) instanceof WalletResult.Applied);
        List<String> before = allRows();
        assertEquals(2, count("ledger_entries"), "the initial grant and the mint");

        for (int i = 0; i < 3; i++) {
            run(source(alice.player()));
            runMainThreadTask();
        }

        assertEquals(before, allRows());
        assertEquals(List.of("Your balance: 100.05 coins", "Your balance: 100.05 coins", "Your balance: 100.05 coins"),
                alice.messages);
    }

    @Test
    void theCommandOnlyEverCallsTheReadApi() throws Exception {
        // The weak reference to the session is the one get() allowed here; it does not wait for anything.
        String source = Files.readString(Path.of("src/main/java/com/ourserver/gamecore/command/BalanceCommand.java"))
                .replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "").replace("session.get()", "");

        for (String forbidden : List.of("\\.mint\\(", "\\.sink\\(", "\\.transfer\\(", "ensureWallet",
                "\\.join\\(", "\\.get\\(", "getExecutor", "getPlayerOrThrow", "\\bdouble\\b", "\\bfloat\\b",
                "java\\.sql", "new Thread", "ExecutorService", "Thread\\.sleep", "DatabaseManager")) {
            assertFalse(source.matches("(?s).*" + forbidden + ".*"), "BalanceCommand uses " + forbidden);
        }
        assertTrue(source.contains("wallets.wallet(id)"));
    }

    // --- who it is about ---

    @Test
    void aPlayersOwnBalanceIsShownToThem() throws Exception {
        addWallet(ALICE, 1234);
        addWallet(BOB, 5);

        run(source(alice.player()));
        runMainThreadTask();

        assertEquals(List.of("Your balance: 12.34 coins"), alice.messages);
        assertEquals(List.of(), bob.messages);
    }

    @Test
    void executeAsAnotherPlayerStillShowsTheSendersOwnBalance() throws Exception {
        addWallet(ALICE, 1234);
        addWallet(BOB, 5);
        FakeSource source = new FakeSource(alice.player(), bob.player());

        run(source.stack());
        runMainThreadTask();

        assertEquals(List.of("Your balance: 12.34 coins"), alice.messages);
        assertEquals(List.of(), bob.messages);
        assertEquals(0, source.executorReads.get(), "the executor must play no part");
    }

    @Test
    void theConsoleIsRefusedEvenWithAPlayerAsExecutor() throws Exception {
        addWallet(BOB, 5);
        FakeSender console = new FakeSender(null);
        FakeSource source = new FakeSource(console.sender(ConsoleCommandSender.class), bob.player());

        assertEquals(0, run(source.stack()));

        assertEquals(List.of(PLAYERS_ONLY), console.messages);
        assertEquals(List.of(), bob.messages);
        assertNoReplyWasScheduled();
    }

    @Test
    void aCommandBlockIsRefusedEvenWithAPlayerAsExecutor() throws Exception {
        addWallet(BOB, 5);
        FakeSender block = new FakeSender(null);
        FakeSource source = new FakeSource(block.sender(BlockCommandSender.class), bob.player());

        assertEquals(0, run(source.stack()));

        assertEquals(List.of(PLAYERS_ONLY), block.messages);
        assertEquals(List.of(), bob.messages);
        assertNoReplyWasScheduled();
    }

    @Test
    void noOtherPlayerCanBeNamedAsAnArgument() throws Exception {
        addWallet(BOB, 5);

        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute(BalanceCommand.NAME + " " + BOB, source(alice.player())));

        assertEquals(List.of(), alice.messages);
        assertNoReplyWasScheduled();
    }

    // --- history ---

    @Test
    void historyListsOnlyTheSendersOwnEntriesNewestFirst() throws Exception {
        addWallet(ALICE, 0);
        addWallet(BOB, 0);
        assertTrue(await(wallets.mint(TransactionId.of("h1"), ALICE, Money.ofMinor(1500), Reason.of("market.sell")))
                instanceof WalletResult.Applied);
        assertTrue(await(wallets.mint(TransactionId.of("h2"), BOB, Money.ofMinor(999), Reason.of("market.sell")))
                instanceof WalletResult.Applied);
        assertTrue(await(wallets.transfer(TransactionId.of("h3"), ALICE, BOB, Money.ofMinor(200), PAY))
                instanceof WalletResult.Applied);
        List<String> before = allRows();

        assertEquals(1, dispatcher.execute(BalanceCommand.NAME + " history", source(alice.player())));
        runMainThreadTask();

        assertEquals(1, alice.messages.size());
        List<String> lines = List.of(alice.messages.get(0).split("\n"));
        assertEquals("Wallet history, page 1 (newest first)", lines.get(0));
        assertEquals("-2.00 test.pay · just now · balance 13.00", lines.get(1));
        assertEquals("+15.00 Sold to the server · just now · balance 15.00", lines.get(2));
        assertEquals(3, lines.size(), "Bob's own sale must not appear");
        assertEquals(List.of(), bob.messages);
        assertEquals(before, allRows(), "reading the history changes nothing");
    }

    @Test
    void historyPagesAreLimitedAndOutOfRangeIsASyntaxError() throws Exception {
        addWallet(ALICE, 0);

        dispatcher.execute(BalanceCommand.NAME + " history 2", source(alice.player()));
        runMainThreadTask();

        assertEquals(List.of("No transactions on page 2. Try /balance history."), alice.messages);
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute(BalanceCommand.NAME + " history 0", source(alice.player())));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute(
                BalanceCommand.NAME + " history " + (BalanceHistory.MAX_PAGE + 1), source(alice.player())));
        assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute(BalanceCommand.NAME + " history " + BOB, source(alice.player())));
    }

    @Test
    void historySharesTheOneLookupAtATimeLimit() throws Exception {
        addWallet(ALICE, 0);
        holdDatabase();

        assertEquals(1, run(source(alice.player())));
        assertEquals(0, dispatcher.execute(BalanceCommand.NAME + " history", source(alice.player())));

        assertEquals(List.of(STILL_CHECKING), alice.messages);
    }

    @Test
    void theConsoleCannotReadAHistory() throws Exception {
        FakeSender console = new FakeSender(null);

        assertEquals(0, dispatcher.execute(BalanceCommand.NAME + " history",
                new FakeSource(console.sender(ConsoleCommandSender.class), null).stack()));

        assertEquals(List.of(PLAYERS_ONLY), console.messages);
        assertNoReplyWasScheduled();
    }

    // --- permission ---

    @Test
    void thePermissionIsTheOneInTheDescriptor() {
        assertEquals("gamecore.balance", BalanceCommand.PERMISSION);
    }

    @Test
    void aPlayerWithoutThePermissionCannotRunIt() throws Exception {
        addWallet(ALICE, 5);
        alice.permissions.clear();

        assertThrows(CommandSyntaxException.class, () -> run(source(alice.player())));

        assertEquals(List.of(), alice.messages);
        assertNoReplyWasScheduled();
    }

    @Test
    void anotherPermissionIsNotEnough() throws Exception {
        addWallet(ALICE, 5);
        alice.permissions.clear();
        alice.permissions.add("gamecore.admin");

        assertThrows(CommandSyntaxException.class, () -> run(source(alice.player())));

        assertNoReplyWasScheduled();
    }

    @Test
    void thePermissionIsCheckedAgainWhenTheCommandRuns() throws Exception {
        addWallet(ALICE, 5);
        ParseResults<CommandSourceStack> parsed = dispatcher.parse(BalanceCommand.NAME, source(alice.player()));
        alice.permissions.clear();

        assertEquals(0, dispatcher.execute(parsed));

        assertEquals(List.of(NO_PERMISSION), alice.messages);
        assertNoReplyWasScheduled();
    }

    @Test
    void thePermissionComesFromTheSenderNotTheExecutor() throws Exception {
        addWallet(ALICE, 5);
        addWallet(BOB, 5);
        alice.permissions.clear();
        FakeSource source = new FakeSource(alice.player(), bob.player());

        assertThrows(CommandSyntaxException.class, () -> run(source.stack()));

        assertEquals(List.of(), alice.messages);
        assertEquals(List.of(), bob.messages);
    }

    // --- not blocking the main thread ---

    @Test
    void theCommandReturnsWhileTheDatabaseIsStillBusy() throws Exception {
        addWallet(ALICE, 1234);
        holdDatabase();

        assertEquals(1, run(source(alice.player())));

        assertEquals(List.of(), alice.messages);
        assertTrue(server.tasks.isEmpty());
        databaseHold.countDown();
        runMainThreadTask();
        assertEquals(List.of("Your balance: 12.34 coins"), alice.messages);
    }

    @Test
    void theReplyIsSentOnTheMainThreadNotTheDatabaseThread() throws Exception {
        addWallet(ALICE, 1234);
        holdDatabase();
        run(source(alice.player()));
        databaseHold.countDown();

        Runnable reply = server.nextTask();

        // Done on the database thread, handed over, and nothing sent until the main thread runs it.
        assertEquals(List.of("GameCore-DB"), server.schedulingThreads);
        assertEquals(List.of(), alice.messages);
        reply.run();
        assertEquals(List.of("Your balance: 12.34 coins"), alice.messages);
        assertEquals(List.of(Thread.currentThread()), alice.messageThreads);
    }

    // --- logging out ---

    @Test
    void aPlayerWhoLoggedOutDuringTheLookupGetsNothing() throws Exception {
        addWallet(ALICE, 1234);
        holdDatabase();
        run(source(alice.player()));

        server.online.remove(ALICE);
        databaseHold.countDown();
        runMainThreadTask();

        assertEquals(List.of(), alice.messages);
        assertEquals(List.of(), server.logged);
    }

    @Test
    void aPlayerWhoLoggedOutAfterTheLookupGetsNothing() throws Exception {
        addWallet(ALICE, 1234);
        run(source(alice.player()));
        Runnable reply = server.nextTask();

        server.online.remove(ALICE);
        reply.run();

        assertEquals(List.of(), alice.messages);
    }

    @Test
    void logoutEventDuringTheLookupDiscardsTheReply() throws Exception {
        addWallet(ALICE, 1234);
        holdDatabase();
        run(source(alice.player()));

        quit(alice);
        databaseHold.countDown();
        runMainThreadTask();

        assertEquals(List.of(), alice.messages);
        assertEquals(List.of(), server.logged);
    }

    @Test
    void logoutAfterTheReplyWasScheduledDiscardsTheReply() throws Exception {
        addWallet(ALICE, 1234);
        run(source(alice.player()));
        Runnable reply = server.nextTask();

        quit(alice);
        reply.run();

        assertEquals(List.of(), alice.messages);
    }

    // The quit event and the session comparison each stop an old reply alone; this needs the event.
    @Test
    void aQuitDiscardsTheReplyEvenIfTheSamePlayerObjectComesBack() throws Exception {
        addWallet(ALICE, 1234);
        run(source(alice.player()));
        Runnable reply = server.nextTask();

        quit(alice);
        server.online.put(ALICE, alice.player());
        reply.run();

        assertEquals(List.of(), alice.messages);
    }

    // --- coming back on a new connection ---

    @Test
    void anOldReplyIsNotSentToTheNewConnection() throws Exception {
        addWallet(ALICE, 1234);
        run(source(alice.player()));
        Runnable reply = server.nextTask();

        quit(alice);
        FakeSender rejoined = reconnect(ALICE);
        reply.run();

        assertEquals(List.of(), alice.messages);
        assertEquals(List.of(), rejoined.messages);
    }

    @Test
    void anOldFailureIsNotSentToTheNewConnection() throws Exception {
        addWallet(ALICE, 1234);
        exec("ALTER TABLE wallets RENAME TO wallets_gone");
        run(source(alice.player()));
        Runnable reply = server.nextTask();

        quit(alice);
        FakeSender rejoined = reconnect(ALICE);
        reply.run();

        assertEquals(List.of(), rejoined.messages);
        assertEquals(Level.WARNING, server.logged.getFirst().getLevel(), "the failure is still logged");
    }

    @Test
    void aPlayerBackOnlineCanAskAgainWhileTheOldLookupIsStillQueued() throws Exception {
        addWallet(ALICE, 1234);
        holdDatabase();
        run(source(alice.player()));

        quit(alice);
        FakeSender rejoined = reconnect(ALICE);
        assertEquals(1, run(source(rejoined.player())));
        databaseHold.countDown();
        runMainThreadTask();
        runMainThreadTask();

        assertEquals(List.of(), alice.messages);
        assertEquals(List.of("Your balance: 12.34 coins"), rejoined.messages);
    }

    @Test
    void anOldLookupFinishingDoesNotReleaseTheNewOne() throws Exception {
        addWallet(ALICE, 1234);
        holdDatabase();
        run(source(alice.player()));
        quit(alice);
        FakeSender rejoined = reconnect(ALICE);
        run(source(rejoined.player()));
        databaseHold.countDown();
        Runnable oldReply = server.nextTask();
        Runnable newReply = server.nextTask();

        oldReply.run();

        assertEquals(0, run(source(rejoined.player())), "the new lookup is still the one in flight");
        newReply.run();
        assertEquals(List.of(STILL_CHECKING, "Your balance: 12.34 coins"), rejoined.messages);
        assertEquals(1, run(source(rejoined.player())));
    }

    @Test
    void theNewSessionIsSafeWhenTheOldReplyRunsLast() throws Exception {
        addWallet(ALICE, 1234);
        holdDatabase();
        run(source(alice.player()));
        quit(alice);
        FakeSender rejoined = reconnect(ALICE);
        run(source(rejoined.player()));
        databaseHold.countDown();
        Runnable oldReply = server.nextTask();
        Runnable newReply = server.nextTask();

        newReply.run();
        oldReply.run();

        assertEquals(List.of(), alice.messages);
        assertEquals(List.of("Your balance: 12.34 coins"), rejoined.messages);
    }

    @Test
    void aLateQuitOfTheOldSessionLeavesTheNewLookupAlone() throws Exception {
        addWallet(ALICE, 1234);
        holdDatabase();
        run(source(alice.player()));
        FakeSender rejoined = reconnect(ALICE);
        assertEquals(1, run(source(rejoined.player())), "a lookup from an earlier session does not hold this one up");

        command.onPlayerQuit(quitEvent(alice));

        assertEquals(0, run(source(rejoined.player())), "the new lookup must survive the old session's quit");
        databaseHold.countDown();
        runMainThreadTask();
        runMainThreadTask();
        assertEquals(List.of(), alice.messages);
        assertEquals(List.of(STILL_CHECKING, "Your balance: 12.34 coins"), rejoined.messages);
    }

    @Test
    void aLateQuitAfterTheOldLookupFinishedLeavesTheNewLookupAlone() throws Exception {
        addWallet(ALICE, 1234);
        run(source(alice.player()));
        runMainThreadTask();
        FakeSender rejoined = reconnect(ALICE);
        holdDatabase();
        run(source(rejoined.player()));

        command.onPlayerQuit(quitEvent(alice));
        databaseHold.countDown();
        runMainThreadTask();

        assertEquals(List.of("Your balance: 12.34 coins"), rejoined.messages);
    }

    @Test
    void aSessionReplacedWithoutAQuitEventGetsNoOldReply() throws Exception {
        addWallet(ALICE, 1234);
        run(source(alice.player()));
        Runnable reply = server.nextTask();

        FakeSender rejoined = reconnect(ALICE);
        reply.run();

        assertEquals(List.of(), alice.messages);
        assertEquals(List.of(), rejoined.messages);
        assertEquals(1, run(source(rejoined.player())));
    }

    @Test
    void anotherPlayersQuitChangesNothing() throws Exception {
        addWallet(ALICE, 1234);
        holdDatabase();
        run(source(alice.player()));

        quit(bob);

        assertEquals(0, run(source(alice.player())));
        databaseHold.countDown();
        runMainThreadTask();
        assertEquals(List.of(STILL_CHECKING, "Your balance: 12.34 coins"), alice.messages);
    }

    @Test
    void aQuitWithNothingWaitingIsHarmless() {
        quit(alice);

        assertEquals(List.of(), server.logged);
    }

    // --- one lookup at a time ---

    @Test
    void repeatingTheCommandDuringALookupQueuesNothingMoreAndSaysSo() throws Exception {
        addWallet(ALICE, 1234);
        holdDatabase();
        assertEquals(1, run(source(alice.player())));

        for (int i = 0; i < 50; i++) {
            assertEquals(0, run(source(alice.player())));
        }

        assertEquals(50, alice.messages.size());
        assertEquals(Set.of(STILL_CHECKING), Set.copyOf(alice.messages));
        databaseHold.countDown();
        finishDatabaseWork();
        assertEquals(1, server.tasks.size(), "only one lookup reached the database");
    }

    @Test
    void theCommandCanBeRepeatedOnceTheReplyHasBeenSent() throws Exception {
        addWallet(ALICE, 1234);
        run(source(alice.player()));
        Runnable reply = server.nextTask();

        assertEquals(0, run(source(alice.player())), "the reply has not been sent yet");
        reply.run();

        assertEquals(1, run(source(alice.player())));
        runMainThreadTask();
        assertEquals(List.of(STILL_CHECKING, "Your balance: 12.34 coins", "Your balance: 12.34 coins"), alice.messages);
    }

    @Test
    void aMissingWalletAlsoReleasesTheLookup() throws Exception {
        run(source(alice.player()));
        runMainThreadTask();

        assertEquals(1, run(source(alice.player())));
        runMainThreadTask();

        assertEquals(List.of(NO_WALLET, NO_WALLET), alice.messages);
    }

    @Test
    void anotherPlayersLookupDoesNotHoldThisOneUp() throws Exception {
        addWallet(ALICE, 1234);
        addWallet(BOB, 5);
        holdDatabase();

        assertEquals(1, run(source(alice.player())));
        assertEquals(1, run(source(bob.player())));

        databaseHold.countDown();
        runMainThreadTask();
        runMainThreadTask();
        assertEquals(List.of("Your balance: 12.34 coins"), alice.messages);
        assertEquals(List.of("Your balance: 0.05 coins"), bob.messages);
    }

    @Test
    void aFailureForOnePlayerLeavesAnothersLookupAlone() throws Exception {
        addWallet(BOB, 5);
        // Queued first and held, so Alice's call fails while Bob's lookup is waiting behind it.
        CompletableFuture<Integer> aliceOnDatabaseThread = database.submit(connection -> {
            try {
                assertTrue(databaseHold.await(WAIT_SECONDS, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return runRefused(alice);
        });
        assertEquals(1, run(source(bob.player())));

        databaseHold.countDown();
        assertEquals(1, await(aliceOnDatabaseThread));
        runMainThreadTask();
        runMainThreadTask();

        assertEquals(List.of(LOOKUP_FAILED), alice.messages);
        assertEquals(List.of("Your balance: 0.05 coins"), bob.messages);
    }

    // --- nothing leaves a player stuck ---

    @Test
    void aDatabaseFailureReleasesTheLookup() throws Exception {
        addWallet(ALICE, 1234);
        exec("ALTER TABLE wallets RENAME TO wallets_gone");
        run(source(alice.player()));
        runMainThreadTask();

        exec("ALTER TABLE wallets_gone RENAME TO wallets");
        assertEquals(1, run(source(alice.player())));
        runMainThreadTask();

        assertEquals(List.of(LOOKUP_FAILED, "Your balance: 12.34 coins"), alice.messages);
    }

    @Test
    void anAlreadyFailedLookupReleasesTheLookup() throws Exception {
        database.close();
        run(source(alice.player()));
        runMainThreadTask();

        assertEquals(1, run(source(alice.player())));
        runMainThreadTask();

        assertEquals(List.of(LOOKUP_FAILED, LOOKUP_FAILED), alice.messages);
    }

    @Test
    void anExceptionFromTheLookupCallItselfIsReportedAndReleasesTheLookup() throws Exception {
        addWallet(ALICE, 1234);

        // On the database thread WalletService.wallet() throws instead of returning a future.
        int result = await(database.<Integer>submit(connection -> runRefused(alice)));
        assertEquals(1, result);
        runMainThreadTask();

        assertEquals(List.of(LOOKUP_FAILED), alice.messages);
        assertTrue(server.logged.getFirst().getThrown() instanceof IllegalStateException);
        assertEquals(1, run(source(alice.player())));
        runMainThreadTask();
        assertEquals(List.of(LOOKUP_FAILED, "Your balance: 12.34 coins"), alice.messages);
    }

    @Test
    void aSchedulerRefusalReleasesTheLookup() throws Exception {
        addWallet(ALICE, 1234);
        server.refusal = new IllegalPluginAccessException("Plugin attempted to register task while disabled");
        run(source(alice.player()));
        finishDatabaseWork();

        server.refusal = null;
        assertEquals(1, run(source(alice.player())));
        runMainThreadTask();

        assertEquals(List.of("Your balance: 12.34 coins"), alice.messages);
    }

    @Test
    void aPlayerNotFoundWhenTheReplyRunsReleasesTheLookup() throws Exception {
        addWallet(ALICE, 1234);
        run(source(alice.player()));
        Runnable reply = server.nextTask();
        Player player = server.online.remove(ALICE);

        reply.run();

        server.online.put(ALICE, player);
        assertEquals(1, run(source(alice.player())));
        runMainThreadTask();
        assertEquals(List.of("Your balance: 12.34 coins"), alice.messages);
    }

    @Test
    void aReplySkippedBecauseThePluginIsDisabledReleasesTheLookup() throws Exception {
        addWallet(ALICE, 1234);
        run(source(alice.player()));
        Runnable reply = server.nextTask();

        server.enabled = false;
        reply.run();
        server.enabled = true;

        assertEquals(List.of(), alice.messages);
        assertEquals(1, run(source(alice.player())));
    }

    @Test
    void aReplyFromBeforeARestartDoesNotDisturbTheNewCommand() throws Exception {
        addWallet(ALICE, 1234);
        holdDatabase();
        run(source(alice.player()));
        // Enabling the plugin again builds a new command, with nothing in flight.
        CommandDispatcher<CommandSourceStack> restarted = new CommandDispatcher<>();
        restarted.getRoot().addChild(new BalanceCommand(wallets, server.plugin()).build());
        assertEquals(1, restarted.execute(BalanceCommand.NAME, source(alice.player())));
        databaseHold.countDown();
        Runnable oldReply = server.nextTask();
        Runnable newReply = server.nextTask();

        server.enabled = false;
        oldReply.run();
        server.enabled = true;

        assertEquals(0, restarted.execute(BalanceCommand.NAME, source(alice.player())));
        newReply.run();
        assertEquals(List.of(STILL_CHECKING, "Your balance: 12.34 coins"), alice.messages);
    }

    // --- failures ---

    @Test
    void aDatabaseFailureIsReportedAndNeverShownAsZero() throws Exception {
        addWallet(ALICE, 1234);
        await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("ALTER TABLE wallets RENAME TO wallets_gone")) {
                statement.execute();
            }
            return null;
        }));

        assertEquals(1, run(source(alice.player())));
        runMainThreadTask();

        assertEquals(List.of(LOOKUP_FAILED), alice.messages);
        LogRecord record = server.logged.getFirst();
        assertEquals(Level.WARNING, record.getLevel());
        assertTrue(record.getMessage().contains(ALICE.toString()), record.getMessage());
        assertNotNull(record.getThrown());
    }

    @Test
    void aClosedDatabaseIsReportedTheSameWayAndDoesNotReachTheCaller() throws Exception {
        database.close();

        assertEquals(1, run(source(alice.player())));
        runMainThreadTask();

        assertEquals(List.of(LOOKUP_FAILED), alice.messages);
        assertEquals(Level.WARNING, server.logged.getFirst().getLevel());
    }

    // --- shutting down ---

    @Test
    void aSchedulerThatRefusesTheReplyIsLoggedAndNothingIsSent() throws Exception {
        addWallet(ALICE, 1234);
        server.refusal = new IllegalPluginAccessException("Plugin attempted to register task while disabled");

        run(source(alice.player()));
        finishDatabaseWork();

        assertEquals(List.of(), alice.messages);
        assertTrue(server.tasks.isEmpty());
        LogRecord record = server.logged.getFirst();
        assertEquals(Level.WARNING, record.getLevel());
        assertTrue(record.getMessage().contains(ALICE.toString()), record.getMessage());
        assertSame(server.refusal, record.getThrown());
    }

    @Test
    void aRefusalOnTheCallingThreadDoesNotReachTheCaller() throws Exception {
        database.close();
        server.refusal = new IllegalPluginAccessException("Plugin attempted to register task while disabled");

        assertEquals(1, run(source(alice.player())));

        assertEquals(List.of(), alice.messages);
        assertEquals(2, server.logged.size(), "the failed lookup and the refused reply");
    }

    @Test
    void aPluginDisabledDuringTheLookupSendsNothing() throws Exception {
        addWallet(ALICE, 1234);
        holdDatabase();
        run(source(alice.player()));

        server.enabled = false;
        databaseHold.countDown();
        runMainThreadTask();

        assertEquals(List.of(), alice.messages);
    }

    @Test
    void aPluginDisabledBeforeTheReplyRunsSendsNothing() throws Exception {
        addWallet(ALICE, 1234);
        run(source(alice.player()));
        Runnable reply = server.nextTask();

        server.enabled = false;
        reply.run();

        assertEquals(List.of(), alice.messages);
    }

    @Test
    void theCommandCannotRunOnADisabledPlugin() throws Exception {
        addWallet(ALICE, 1234);
        server.enabled = false;

        assertThrows(CommandSyntaxException.class, () -> run(source(alice.player())));

        assertEquals(List.of(), alice.messages);
        assertNoReplyWasScheduled();
    }

    // --- registering ---

    @Test
    void registeringAddsTheCommandAndItsAlias() {
        FakeRegistrar registrar = new FakeRegistrar(Set.of("balance", "bal", "gamecore:balance", "gamecore:bal"));

        command.register(registrar.commands());

        assertEquals("balance", registrar.node.getName());
        assertEquals(List.of("bal"), List.copyOf(registrar.aliases));
        assertEquals(BalanceCommand.DESCRIPTION, registrar.description);
        assertEquals(List.of(), server.logged);
    }

    @Test
    void anAliasTakenByAnotherPluginIsLogged() {
        FakeRegistrar registrar = new FakeRegistrar(Set.of("balance", "gamecore:balance", "gamecore:bal"));

        command.register(registrar.commands());

        assertEquals(1, server.logged.size());
        assertEquals(Level.WARNING, server.logged.getFirst().getLevel());
        assertTrue(server.logged.getFirst().getMessage().contains("/bal"));
    }

    @Test
    void theRegisteredCommandIsTheOneThatRuns() throws Exception {
        addWallet(ALICE, 1234);
        FakeRegistrar registrar = new FakeRegistrar(Set.of("balance", "bal"));
        command.register(registrar.commands());
        CommandDispatcher<CommandSourceStack> registered = new CommandDispatcher<>();
        registered.getRoot().addChild(registrar.node);

        assertEquals(1, registered.execute("balance", source(alice.player())));
        runMainThreadTask();

        assertEquals(List.of("Your balance: 12.34 coins"), alice.messages);
    }

    // --- helpers ---

    private int run(CommandSourceStack source) throws CommandSyntaxException {
        return dispatcher.execute(BalanceCommand.NAME, source);
    }

    // For use on the database thread, where the checked exception has nowhere to go.
    private int runRefused(FakeSender sender) {
        try {
            return run(source(sender.player()));
        } catch (CommandSyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static CommandSourceStack source(CommandSender sender) {
        return new FakeSource(sender, sender instanceof Entity entity ? entity : null).stack();
    }

    // The player leaves: the server drops them from its online list and then fires the event.
    private void quit(FakeSender sender) {
        server.online.remove(sender.id);
        command.onPlayerQuit(quitEvent(sender));
    }

    private static PlayerQuitEvent quitEvent(FakeSender sender) {
        return new PlayerQuitEvent(sender.player(), Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED);
    }

    // A new login with the same UUID: a new Player object, which is what tells the sessions apart.
    private FakeSender reconnect(UUID id) {
        FakeSender rejoined = new FakeSender(id);
        server.online.put(id, rejoined.player());
        return rejoined;
    }

    private void runMainThreadTask() throws InterruptedException {
        server.nextTask().run();
    }

    private void assertNoReplyWasScheduled() throws Exception {
        finishDatabaseWork();
        assertTrue(server.tasks.isEmpty());
    }

    // Holds the database thread until the test counts databaseHold down, so a lookup queues behind it.
    private void holdDatabase() throws Exception {
        CountDownLatch holding = new CountDownLatch(1);
        database.submit(connection -> {
            holding.countDown();
            try {
                assertTrue(databaseHold.await(WAIT_SECONDS, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return null;
        });
        assertTrue(holding.await(WAIT_SECONDS, TimeUnit.SECONDS));
    }

    // Work and its callbacks run in order on one thread, so this returns after anything queued earlier.
    private void finishDatabaseWork() throws Exception {
        await(database.submit(connection -> null));
    }

    private void addPlayer(UUID id) throws Exception {
        exec("INSERT INTO players VALUES ('" + id + "', 'p" + id.toString().substring(0, 8) + "', 1, 1)");
    }

    // A wallet with a set balance and no ledger entry: the command only reads the balance.
    private void addWallet(UUID id, long minor) throws Exception {
        addPlayer(id);
        exec("INSERT INTO wallets (player_uuid, balance_minor, created_at, updated_at) VALUES ('"
                + id + "', " + minor + ", 1, 2)");
    }

    private void exec(String sql) throws Exception {
        await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.execute();
            }
            return null;
        }));
    }

    private long count(String table) throws Exception {
        return rows(table).size();
    }

    private List<String> allRows() throws Exception {
        List<String> rows = new ArrayList<>();
        for (String table : List.of("players", "wallets", "ledger_entries")) {
            rows.addAll(rows(table));
        }
        return rows;
    }

    // Every column of every row: a changed balance or timestamp shows as a different string.
    private List<String> rows(String table) throws Exception {
        return await(database.submit(connection -> {
            List<String> rows = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("SELECT * FROM " + table + " ORDER BY 1");
                 ResultSet result = statement.executeQuery()) {
                ResultSetMetaData columns = result.getMetaData();
                while (result.next()) {
                    StringBuilder row = new StringBuilder(table);
                    for (int i = 1; i <= columns.getColumnCount(); i++) {
                        row.append('|').append(result.getString(i));
                    }
                    rows.add(row.toString());
                }
            }
            return rows;
        }));
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    /** The plugin, server and scheduler the command uses. Replies queue here until the test runs them. */
    private static final class FakeServer {

        final Map<UUID, Player> online = new ConcurrentHashMap<>();
        final BlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
        final List<String> schedulingThreads = new CopyOnWriteArrayList<>();
        final List<LogRecord> logged = new CopyOnWriteArrayList<>();
        volatile boolean enabled = true;
        volatile RuntimeException refusal;

        private final Logger logger = capturingLogger();
        private final Plugin plugin = proxy(Plugin.class, (proxy, method, args) -> switch (method.getName()) {
            case "getServer" -> server();
            case "isEnabled" -> enabled;
            case "getLogger" -> logger;
            default -> throw new UnsupportedOperationException(method.getName());
        });

        Plugin plugin() {
            return plugin;
        }

        Runnable nextTask() throws InterruptedException {
            Runnable task = tasks.poll(WAIT_SECONDS, TimeUnit.SECONDS);
            assertNotNull(task, "no reply was scheduled");
            return task;
        }

        private Server server() {
            return proxy(Server.class, (proxy, method, args) -> switch (method.getName()) {
                case "getScheduler" -> scheduler();
                case "getPlayer" -> online.get((UUID) args[0]);
                default -> throw new UnsupportedOperationException(method.getName());
            });
        }

        private BukkitScheduler scheduler() {
            return proxy(BukkitScheduler.class, (proxy, method, args) -> {
                assertEquals("runTask", method.getName());
                assertSame(plugin, args[0]);
                if (refusal != null) {
                    throw refusal;
                }
                schedulingThreads.add(Thread.currentThread().getName());
                tasks.add((Runnable) args[1]);
                return null;
            });
        }

        private Logger capturingLogger() {
            Logger captured = Logger.getAnonymousLogger();
            captured.setUseParentHandlers(false);
            captured.addHandler(new Handler() {
                @Override
                public void publish(LogRecord record) {
                    logged.add(record);
                }

                @Override
                public void flush() {
                }

                @Override
                public void close() {
                }
            });
            return captured;
        }
    }

    /** Someone who can send commands and receive messages: a player, the console or a command block. */
    private static final class FakeSender {

        final List<String> messages = new CopyOnWriteArrayList<>();
        final List<Thread> messageThreads = new CopyOnWriteArrayList<>();
        final Set<String> permissions = ConcurrentHashMap.newKeySet();
        final UUID id;
        private Player player;

        FakeSender(UUID id) {
            this.id = id;
            permissions.add(BalanceCommand.PERMISSION);
        }

        // Always the same object, as on a server: one login session has one Player.
        synchronized Player player() {
            if (player == null) {
                player = sender(Player.class);
            }
            return player;
        }

        <T extends CommandSender> T sender(Class<T> type) {
            return proxy(type, (proxy, method, args) -> switch (method.getName()) {
                case "getUniqueId" -> id;
                case "hasPermission" -> permissions.contains((String) args[0]);
                case "sendMessage" -> {
                    messages.add(PlainTextComponentSerializer.plainText().serialize((Component) args[0]));
                    messageThreads.add(Thread.currentThread());
                    yield null;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            });
        }
    }

    /** The command source. Anything but the sender and the executor would fail the test. */
    private static final class FakeSource {

        final AtomicInteger executorReads = new AtomicInteger();
        private final CommandSender sender;
        private final Entity executor;

        FakeSource(CommandSender sender, Entity executor) {
            this.sender = sender;
            this.executor = executor;
        }

        CommandSourceStack stack() {
            return proxy(CommandSourceStack.class, (proxy, method, args) -> switch (method.getName()) {
                case "getSender" -> sender;
                case "getExecutor" -> {
                    executorReads.incrementAndGet();
                    yield executor;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            });
        }
    }

    /** Paper's command registrar; keeps what it was given and answers with the labels the test chose. */
    private static final class FakeRegistrar {

        LiteralCommandNode<CommandSourceStack> node;
        String description;
        Collection<String> aliases;
        private final Set<String> labels;

        FakeRegistrar(Set<String> labels) {
            this.labels = labels;
        }

        @SuppressWarnings("unchecked")
        Commands commands() {
            return proxy(Commands.class, (proxy, method, args) -> {
                assertEquals("register", method.getName());
                node = (LiteralCommandNode<CommandSourceStack>) args[0];
                description = (String) args[1];
                aliases = (Collection<String>) args[2];
                return labels;
            });
        }
    }
}
