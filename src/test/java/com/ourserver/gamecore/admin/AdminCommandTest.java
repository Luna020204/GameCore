package com.ourserver.gamecore.admin;

import com.ourserver.gamecore.economy.RejectReason;
import com.ourserver.gamecore.economy.WalletResult;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The parts of /gcadmin that need no server. Commands themselves are checked on a real server. */
class AdminCommandTest {

    private static String plain(net.kyori.adventure.text.Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    @Test
    void adminTransactionsAreMarkedAndUnique() {
        String first = AdminCommand.adminTransaction().value();
        assertTrue(first.startsWith("admin:"));
        assertNotEquals(first, AdminCommand.adminTransaction().value());
    }

    @Test
    void adminReasonsAreSeparateFromPlayerActivity() {
        assertEquals("admin.grant", AdminCommand.GRANT.code());
        assertEquals("admin.take", AdminCommand.TAKE.code());
        assertEquals("admin.reset", AdminCommand.RESET.code());
    }

    @Test
    void rejectedChangesExplainWhy() {
        assertEquals("Refused: the wallet does not have that much.", plain(AdminCommand.walletReply(
                new WalletResult.Rejected(RejectReason.INSUFFICIENT_FUNDS, "x"), "Steve", "Took <amount> from <name>.")));
        assertEquals("Refused: that player has no wallet.", plain(AdminCommand.walletReply(
                new WalletResult.Rejected(RejectReason.NO_WALLET, "x"), "Steve", "Granted <amount> to <name>.")));
    }

    @Test
    void curvePricesInMinorUnitsAreShownAsCoins() {
        assertEquals("1.5000", AdminCommand.coins(new java.math.BigDecimal("150")));
        assertEquals("0.0123", AdminCommand.coins(new java.math.BigDecimal("1.234567")));
    }

    @Test
    void switchStartsInTheStoredStateAndFlips() {
        AutoSellSwitch running = new AutoSellSwitch(false);
        assertTrue(running.allowsNewSales());
        running.set(true);
        assertFalse(running.allowsNewSales());
        assertTrue(new AutoSellSwitch(true).stopped());
    }
}
