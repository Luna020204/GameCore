package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.guide.GuidePages;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** /guide states how often a terminal sells; it must say what the sell cycle really does. */
class GuideSellIntervalTest {

    @Test
    void theGuideStatesTheRealSellInterval() {
        assertEquals(TerminalSellCycle.INTERVAL_TICKS / 20, GuidePages.TERMINAL_SELL_SECONDS);
    }
}
