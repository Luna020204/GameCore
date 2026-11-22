package com.ourserver.gamecore.command;

import com.ourserver.gamecore.economy.LedgerEntry;
import com.ourserver.gamecore.economy.LedgerEntryType;
import com.ourserver.gamecore.economy.LedgerTypeCode;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.Reason;
import com.ourserver.gamecore.economy.TransactionId;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The lines {@code /balance history} prints, without a server or database. */
class BalanceHistoryTest {

    private static final UUID ME = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID OTHER = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final long NOW = 1_800_000_000_000L;
    private static final long MINUTE = 60_000L;

    private static String text(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static LedgerEntry received(long id, long minor, String reason, long balanceAfter, long at) {
        return new LedgerEntry(id, TransactionId.of("t" + id), LedgerTypeCode.of(LedgerEntryType.MINT),
                Optional.empty(), Optional.of(ME), Money.ofMinor(minor), Reason.of(reason),
                OptionalLong.empty(), OptionalLong.of(balanceAfter), at);
    }

    private static LedgerEntry paid(long id, long minor, String reason, long balanceAfter, long at) {
        return new LedgerEntry(id, TransactionId.of("t" + id), LedgerTypeCode.of(LedgerEntryType.SINK),
                Optional.of(ME), Optional.empty(), Money.ofMinor(minor), Reason.of(reason),
                OptionalLong.of(balanceAfter), OptionalLong.empty(), at);
    }

    @Test
    void aPayoutAndAPaymentShowSignLabelAgeAndBalance() {
        assertEquals("+121.50 Auto-Sell Terminal payout · 5m ago · balance 1121.50",
                text(BalanceHistory.line(received(2, 12_150, "terminal.sell", 112_150, NOW - 5 * MINUTE), ME, NOW)));
        assertEquals("-615.00 Claim purchase · 3h ago · balance 385.00",
                text(BalanceHistory.line(paid(1, 61_500, "claim.purchase", 38_500, NOW - 180 * MINUTE), ME, NOW)));
    }

    @Test
    void aTransferIsSignedFromTheViewersSideAndDoesNotNameTheOtherPlayer() {
        LedgerEntry transfer = new LedgerEntry(3, TransactionId.of("t3"), LedgerTypeCode.of(LedgerEntryType.TRANSFER),
                Optional.of(OTHER), Optional.of(ME), Money.ofMinor(200), Reason.of("player.pay"),
                OptionalLong.of(0), OptionalLong.of(700), NOW);

        String mine = text(BalanceHistory.line(transfer, ME, NOW));
        String theirs = text(BalanceHistory.line(transfer, OTHER, NOW));

        assertEquals("+2.00 player.pay · just now · balance 7.00", mine);
        assertEquals("-2.00 player.pay · just now · balance 0.00", theirs);
        assertFalse(mine.contains(OTHER.toString()));
    }

    @Test
    void anEntryTheViewerIsNotPartOfIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> BalanceHistory.line(received(1, 100, "market.sell", 100, NOW), OTHER, NOW));
    }

    @Test
    void everyReasonWrittenTodayHasALabelAndUnknownCodesShowAsTheyAre() {
        for (String code : List.of("market.sell", "terminal.sell", "claim.purchase", "claim.renewal",
                "admin.grant", "admin.take", "admin.reset")) {
            assertFalse(BalanceHistory.label(code).equals(code), code + " should have a label");
        }
        assertEquals("future.reason", BalanceHistory.label("future.reason"));
    }

    @ParameterizedTest
    @CsvSource({
            "0, just now",
            "59999, just now",
            "60000, 1m ago",
            "3599999, 59m ago",
            "3600000, 1h ago",
            "172799999, 47h ago",
            "172800000, 2d ago",
            "-5000, just now"
    })
    void agesAreShort(long elapsed, String expected) {
        assertEquals(expected, BalanceHistory.ago(NOW - elapsed, NOW));
    }

    @Test
    void pagesSplitTheEntriesAndPointToTheNextOne() {
        List<LedgerEntry> entries = new ArrayList<>();
        for (int i = 20; i >= 1; i--) {
            entries.add(received(i, i * 100L, "market.sell", i * 100L, NOW));
        }

        List<String> first = List.of(text(BalanceHistory.page(entries.subList(0, BalanceHistory.rowsToRead(1)), ME, 1, NOW))
                .split("\n"));
        List<String> third = List.of(text(BalanceHistory.page(entries, ME, 3, NOW)).split("\n"));

        assertEquals("Wallet history, page 1 (newest first)", first.get(0));
        assertEquals(1 + BalanceHistory.PER_PAGE + 1, first.size());
        assertTrue(first.get(1).startsWith("+20.00 "));
        assertEquals("Older: /balance history 2", first.get(first.size() - 1));
        assertEquals("Wallet history, page 3 (newest first)", third.get(0));
        assertEquals(1 + 4, third.size(), "entries 17-20 on page 3 and no pointer past the end");
        assertTrue(third.get(4).startsWith("+1.00 "));
    }

    @Test
    void emptyHistoryAndAPagePastTheEnd() {
        assertEquals("No transactions yet.", text(BalanceHistory.page(List.of(), ME, 1, NOW)));
        assertEquals("No transactions on page 2. Try /balance history.",
                text(BalanceHistory.page(List.of(received(1, 100, "market.sell", 100, NOW)), ME, 2, NOW)));
    }

    @Test
    void theLastPageDoesNotPointFurtherAndEveryPageFitsOneLedgerRead() {
        List<LedgerEntry> entries = new ArrayList<>();
        for (int i = BalanceHistory.rowsToRead(BalanceHistory.MAX_PAGE); i >= 1; i--) {
            entries.add(received(i, 100, "market.sell", 100, NOW));
        }
        List<String> last = List.of(text(BalanceHistory.page(entries, ME, BalanceHistory.MAX_PAGE, NOW)).split("\n"));

        assertEquals("Older entries are not shown here.", last.get(last.size() - 1));
        assertTrue(BalanceHistory.rowsToRead(BalanceHistory.MAX_PAGE) <= 100);
        assertThrows(IllegalArgumentException.class, () -> BalanceHistory.rowsToRead(0));
        assertThrows(IllegalArgumentException.class, () -> BalanceHistory.rowsToRead(BalanceHistory.MAX_PAGE + 1));
    }
}
