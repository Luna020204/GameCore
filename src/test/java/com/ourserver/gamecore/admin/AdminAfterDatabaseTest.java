package com.ourserver.gamecore.admin;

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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Found on a real server by the bot test: a wallet change followed by its admin event failed with
 * "Already on the database thread", after the money had already moved, so nothing was audited and
 * the admin was told it failed. The database is held busy here so the next stage is sure to run on
 * the database thread, the way it did on the server.
 */
@Timeout(60)
class AdminAfterDatabaseTest {

    private static final UUID PLAYER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private final Logger logger = Logger.getLogger(AdminAfterDatabaseTest.class.getName());

    @TempDir
    Path tempDir;

    private DatabaseManager database;
    private WalletService wallets;
    private AdminAudit audit;

    @BeforeEach
    void open() throws Exception {
        database = new DatabaseManager(tempDir.resolve("gamecore.db"), logger);
        await(database.open());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), logger).migrate(database));
        wallets = EconomyServices.create(database, new EconomySettings(0), Clock.systemUTC(), logger).wallets();
        audit = new AdminAudit(database, Clock.systemUTC());
        exec("INSERT INTO players (player_uuid, last_known_name, first_seen_at, last_seen_at) VALUES ('" + PLAYER + "', 'p', 1, 1)");
        exec("INSERT INTO wallets (player_uuid, balance_minor, created_at, updated_at) VALUES ('" + PLAYER + "', 0, 1, 1)");
    }

    @AfterEach
    void close() {
        database.close();
    }

    @Test
    void aPlainThenComposeFailsOnTheDatabaseThreadAfterTheMoneyMoved() throws Exception {
        CountDownLatch release = holdDatabase();
        CompletableFuture<?> chained = wallets.mint(TransactionId.of("t1"), PLAYER, Money.ofMinor(1000), Reason.of("admin.grant"))
                .thenCompose(result -> audit.record(null, "wallet.grant", "test"));
        release.countDown();

        ExecutionException failure = assertThrows(ExecutionException.class, () -> chained.get(30, TimeUnit.SECONDS));
        assertTrue(failure.getCause() instanceof IllegalStateException, String.valueOf(failure.getCause()));
        assertEquals(1000, balance(), "the grant itself went through");
        assertEquals(0, await(audit.recent(10)).size(), "but nothing was audited");
    }

    @Test
    void afterDatabaseRecordsTheEventToo() throws Exception {
        CountDownLatch release = holdDatabase();
        CompletableFuture<WalletResult> chained = AdminCommand.afterDatabase(
                wallets.mint(TransactionId.of("t1"), PLAYER, Money.ofMinor(1000), Reason.of("admin.grant")),
                result -> audit.record(null, "wallet.grant", "test").thenApply(event -> result));
        release.countDown();

        assertInstanceOf(WalletResult.Applied.class, chained.get(30, TimeUnit.SECONDS));
        assertEquals(1000, balance());
        assertEquals("wallet.grant", await(audit.recent(10)).getFirst().action());
    }

    // Blocks the database thread until the returned latch is released, so work queued meanwhile completes there.
    private CountDownLatch holdDatabase() throws Exception {
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        database.submit(connection -> {
            holding.countDown();
            try {
                assertTrue(release.await(30, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return null;
        });
        assertTrue(holding.await(30, TimeUnit.SECONDS));
        return release;
    }

    private long balance() throws Exception {
        return await(wallets.wallet(PLAYER)).orElseThrow().balance().minor();
    }

    private void exec(String sql) throws Exception {
        await(database.submit(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.execute();
            }
            return null;
        }));
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(30, TimeUnit.SECONDS);
    }
}
