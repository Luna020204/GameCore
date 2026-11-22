package com.ourserver.gamecore.report;

import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import com.ourserver.gamecore.economy.AuditReport;
import com.ourserver.gamecore.economy.EconomyServices;
import com.ourserver.gamecore.economy.EconomySettings;
import com.ourserver.gamecore.economy.LedgerAudit;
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

/** What /gcaudit says about a real ledger on a temporary SQLite file. */
@Timeout(60)
class LedgerAuditCommandTest {

    private static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private final Logger logger = Logger.getLogger(LedgerAuditCommandTest.class.getName());

    @TempDir
    Path tempDir;

    private DatabaseManager database;
    private WalletService wallets;

    @BeforeEach
    void open() throws Exception {
        database = new DatabaseManager(tempDir.resolve("gamecore.db"), logger);
        await(database.open());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), logger).migrate(database));
        wallets = EconomyServices.create(database, new EconomySettings(0), Clock.systemUTC(), logger).wallets();
        for (UUID id : List.of(ALICE, BOB)) {
            exec("INSERT INTO players (player_uuid, last_known_name, first_seen_at, last_seen_at) VALUES ('" + id + "', 'p', 1, 1)");
            exec("INSERT INTO wallets (player_uuid, balance_minor, created_at, updated_at) VALUES ('" + id + "', 0, 1, 1)");
        }
        assertInstanceOf(WalletResult.Applied.class,
                await(wallets.mint(TransactionId.of("t1"), ALICE, Money.ofMinor(150_000), Reason.of("market.sell"))));
        assertInstanceOf(WalletResult.Applied.class,
                await(wallets.sink(TransactionId.of("t2"), ALICE, Money.ofMinor(61_500), Reason.of("claim.purchase"))));
        assertInstanceOf(WalletResult.Applied.class,
                await(wallets.transfer(TransactionId.of("t3"), ALICE, BOB, Money.ofMinor(500), Reason.of("player.pay"))));
    }

    @AfterEach
    void close() {
        database.close();
    }

    @Test
    void aConsistentLedgerPasses() throws Exception {
        AuditReport report = await(new LedgerAudit(database).run());

        assertEquals(List.of(
                "Ledger audit: every wallet matches the ledger",
                "Read 2 wallet(s) and 3 ledger entries. Nothing was changed.",
                "All balances 885.00 coins; ledger says 885.00 (created minus removed): PASS",
                "Balance vs own entries: 0 mismatch(es)",
                "Latest entry vs balance: 0 mismatch(es)"), lines(report));
        assertEquals("PASS: 2 wallet(s), 3 entries; balances 885.00 vs ledger 885.00; 0 balance mismatch(es),"
                + " 0 recorded-balance mismatch(es), 0 unverifiable", LedgerAuditCommand.summary(report));
    }

    @Test
    void aBalanceChangedOutsideTheLedgerIsCaught() throws Exception {
        // As if money had been duplicated: Bob's balance rises with no ledger entry behind it.
        exec("UPDATE wallets SET balance_minor = 100500 WHERE player_uuid = '" + BOB + "'");

        AuditReport report = await(new LedgerAudit(database).run());

        assertEquals(AuditReport.Result.MISMATCH, report.result());
        assertEquals(List.of(
                "Ledger audit: something does not add up",
                "Read 2 wallet(s) and 3 ledger entries. Nothing was changed.",
                "All balances 1885.00 coins; ledger says 885.00 (created minus removed): MISMATCH",
                "Balance vs own entries: 1 mismatch(es)",
                "  " + BOB + ": balance 1005.00, entries add up to 5.00",
                "Latest entry vs balance: 1 mismatch(es)",
                "  " + BOB + ": entry 3 recorded 5.00, balance is 1005.00"), lines(report));
    }

    @Test
    void coinsHandleNegativeAndHugeAmounts() {
        assertEquals("-12.05", LedgerAuditCommand.coins(-1205));
        assertEquals("0.00", LedgerAuditCommand.coins(0));
        assertEquals("92233720368547758.07", LedgerAuditCommand.coins(Long.MAX_VALUE));
    }

    private static List<String> lines(AuditReport report) {
        return List.of(PlainTextComponentSerializer.plainText().serialize(LedgerAuditCommand.report(report)).split("\n"));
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
