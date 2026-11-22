package com.ourserver.gamecore.report;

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
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The /gcecon report over a real ledger on a temporary SQLite file. */
@Timeout(60)
class EconomyFlowTest {

    private static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private final Logger logger = Logger.getLogger(EconomyFlowTest.class.getName());

    @TempDir
    Path tempDir;

    private DatabaseManager database;
    private WalletService wallets;
    private int tx;

    @BeforeEach
    void open() throws Exception {
        database = new DatabaseManager(tempDir.resolve("gamecore.db"), logger);
        await(database.open());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), logger).migrate(database));
        wallets = EconomyServices.create(database, new EconomySettings(0), Clock.systemUTC(), logger).wallets();
        addWallet(ALICE, "Alice");
        addWallet(BOB, "Bob");
    }

    @AfterEach
    void close() {
        database.close();
    }

    @Test
    void mintsSinksAndTransfersAreGroupedByReasonWithAdminApart() throws Exception {
        mint(ALICE, 150_000, "market.sell");
        mint(ALICE, 50_000, "terminal.sell");
        mint(BOB, 10_000, "market.sell");
        mint(BOB, 100_000, "admin.grant");
        sink(ALICE, 61_500, "claim.purchase");
        sink(BOB, 20_000, "claim.renewal");
        transfer(ALICE, BOB, 1_000, "player.pay");

        EconomyFlow flow = read(0);

        assertEquals(210_000, flow.mintedMinor(false));
        assertEquals(310_000, flow.mintedMinor(true));
        assertEquals(81_500, flow.sunkMinor(false));
        assertEquals(List.of(new EconomyFlow.ReasonTotal("market.sell", 2, 160_000),
                new EconomyFlow.ReasonTotal("admin.grant", 1, 100_000),
                new EconomyFlow.ReasonTotal("terminal.sell", 1, 50_000)), flow.minted());
        assertEquals(List.of(new EconomyFlow.ReasonTotal("player.pay", 1, 1_000)), flow.moved());
        assertEquals(List.of(new EconomyFlow.PlayerFlow(ALICE, "Alice", 200_000, 61_500),
                new EconomyFlow.PlayerFlow(BOB, "Bob", 10_000, 20_000)), flow.players());
    }

    @Test
    void theReportReadsWellAndKeepsAdminMoneyOutOfTheNet() throws Exception {
        mint(ALICE, 150_000, "market.sell");
        mint(BOB, 100_000, "admin.grant");
        sink(ALICE, 61_500, "claim.purchase");

        List<String> lines = List.of(PlainTextComponentSerializer.plainText()
                .serialize(EconomyReportCommand.report(read(0), 24)).split("\n"));

        assertEquals(List.of(
                "Economy, last 24h (admin adjustments shown apart)",
                "Issued by play: +1500.00 (market.sell 1500.00 in 1, admin.grant 1000.00 in 1, admin)",
                "Taken back by play: -615.00 (claim.purchase 615.00 in 1)",
                "Net from play: +885.00 coins; admin adjustments +1000.00 coins",
                "Players (sale income / claim spending):",
                "  Alice 1500.00 / 615.00 (income covers claims 2.43x)"), lines);
    }

    @Test
    void onlyEntriesInsideThePeriodCount() throws Exception {
        mint(ALICE, 150_000, "market.sell");

        EconomyFlow flow = read(System.currentTimeMillis() + 60_000);

        assertEquals(0, flow.mintedMinor(true));
        assertTrue(flow.players().isEmpty());
        assertEquals("No player sold to the server or paid for a claim.", PlainTextComponentSerializer.plainText()
                .serialize(EconomyReportCommand.report(flow, 1)).split("\n")[4]);
    }

    @Test
    void coverageIsTruncatedToHundredths() {
        assertEquals("(income covers claims 0.33x)",
                EconomyReportCommand.coverage(new EconomyFlow.PlayerFlow(ALICE, "Alice", 100, 300)));
        assertEquals("(no claim spending)",
                EconomyReportCommand.coverage(new EconomyFlow.PlayerFlow(ALICE, "Alice", 100, 0)));
    }

    private EconomyFlow read(long since) throws Exception {
        return await(database.submit(connection -> EconomyFlowQuery.read(connection, since)));
    }

    private void mint(UUID to, long minor, String reason) throws Exception {
        assertInstanceOf(WalletResult.Applied.class,
                await(wallets.mint(TransactionId.of("t" + ++tx), to, Money.ofMinor(minor), Reason.of(reason))));
    }

    private void sink(UUID from, long minor, String reason) throws Exception {
        assertInstanceOf(WalletResult.Applied.class,
                await(wallets.sink(TransactionId.of("t" + ++tx), from, Money.ofMinor(minor), Reason.of(reason))));
    }

    private void transfer(UUID from, UUID to, long minor, String reason) throws Exception {
        assertInstanceOf(WalletResult.Applied.class,
                await(wallets.transfer(TransactionId.of("t" + ++tx), from, to, Money.ofMinor(minor), Reason.of(reason))));
    }

    private void addWallet(UUID id, String name) throws Exception {
        exec("INSERT INTO players (player_uuid, last_known_name, first_seen_at, last_seen_at) VALUES ('" + id + "', '"
                + name + "', 1, 1)");
        exec("INSERT INTO wallets (player_uuid, balance_minor, created_at, updated_at) VALUES ('" + id + "', 0, 1, 1)");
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
