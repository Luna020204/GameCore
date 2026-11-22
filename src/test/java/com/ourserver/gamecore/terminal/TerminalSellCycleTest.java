package com.ourserver.gamecore.terminal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GC-306: the sell cycle's decisions. Visiting chunks, taking stock and paying need a running server
 * and are checked on a real server (docs/terminal.md).
 */
class TerminalSellCycleTest {

    @Test
    void sellsEvery60Seconds() {
        assertEquals(1200L, TerminalSellCycle.INTERVAL_TICKS);
    }

    @Test
    void sellsOnlyWhileTheOwnerIsOnlineNotPausedAndNoSaleIsRunning() {
        assertTrue(TerminalSellCycle.shouldSell(true, false, false));
        assertFalse(TerminalSellCycle.shouldSell(false, false, false), "owner offline");
        assertFalse(TerminalSellCycle.shouldSell(true, true, false), "paused");
        assertFalse(TerminalSellCycle.shouldSell(true, false, true), "last sale still running");
    }

    @Test
    void salesAreRecordedWithTheirOwnReason() {
        assertEquals("terminal.sell", TerminalSellCycle.REASON.code());
    }
}
