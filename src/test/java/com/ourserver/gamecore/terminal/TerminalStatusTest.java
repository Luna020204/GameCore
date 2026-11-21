package com.ourserver.gamecore.terminal;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The paused flag and last sale kept on a terminal, and how /terminal info shows them. */
class TerminalStatusTest {

    @Test
    void aTerminalWithNothingStoredIsRunningWithNoSale() {
        assertEquals(TerminalStatus.NEW, TerminalStatus.decode(field -> null));
    }

    @Test
    void statusSurvivesEncodeAndDecode() {
        TerminalStatus status = TerminalStatus.NEW.withPaused(true).withSale(19_155, 1_795_230_211_747L);
        Map<String, String> stored = new HashMap<>(status.encode());

        assertEquals(status, TerminalStatus.decode(stored::get));
        assertEquals("true", stored.get(TerminalStatus.PAUSED));
    }

    @Test
    void resumingRemovesThePausedField() {
        Map<String, String> encoded = TerminalStatus.NEW.withPaused(true).withPaused(false).encode();

        assertEquals(null, encoded.get(TerminalStatus.PAUSED));
    }

    @Test
    void unreadableValuesCountAsMissing() {
        Map<String, String> stored = Map.of(TerminalStatus.PAUSED, "yes",
                TerminalStatus.LAST_SALE_MINOR, "lots", TerminalStatus.LAST_SALE_AT, "5");

        assertEquals(TerminalStatus.NEW, TerminalStatus.decode(stored::get));
        assertEquals(TerminalStatus.NEW, TerminalStatus.decode(Map.of(TerminalStatus.LAST_SALE_MINOR, "-1",
                TerminalStatus.LAST_SALE_AT, "5")::get));
    }

    @Test
    void aSaleNeedsAmountAndTime() {
        assertThrows(IllegalArgumentException.class,
                () -> new TerminalStatus(false, OptionalLong.of(1), OptionalLong.empty()));
    }

    @Test
    void infoTextsReadNaturally() {
        assertEquals("none yet", TerminalCommand.lastSale(TerminalStatus.NEW, 0));
        assertEquals("191.55 coins, 5 minutes ago",
                TerminalCommand.lastSale(TerminalStatus.NEW.withSale(19_155, 0), 5 * 60_000 + 30_000));
        assertEquals("just now", TerminalCommand.ago(59_000));
        assertEquals("1 hour ago", TerminalCommand.ago(3_600_000));
        assertEquals("2 days ago", TerminalCommand.ago(2 * 86_400_000L));
        assertEquals("<yellow>Paused", TerminalCommand.state(true, true));
        assertEquals("<green>Selling every 60 seconds", TerminalCommand.state(false, true));
        assertEquals("<red>Stopped (owner offline)", TerminalCommand.state(false, false));
        assertEquals("<red>Stopped (its claim expired)", TerminalCommand.state(false, true, false));
        assertEquals("<green>Selling every 60 seconds", TerminalCommand.state(false, true, true));
    }

    @Test
    void changingTheRecipientKeepsEverythingElse() {
        TerminalBlockData data = TerminalBlockData.placedBy(UUID.randomUUID(), 10);
        UUID friend = UUID.randomUUID();

        TerminalBlockData changed = data.withPayoutRecipient(friend);

        assertEquals(friend, changed.payoutRecipient());
        assertEquals(data.terminalId(), changed.terminalId());
        assertEquals(data.registeredOwner(), changed.registeredOwner());
        assertEquals(data.placedAt(), changed.placedAt());
    }
}
