package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.terminal.CensusSnapshot.TerminalState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The census classification, CSV row and log line, without a server (GDD 6.2). */
class TerminalCensusTest {

    // 2026-11-21T22:31:05Z
    private static final long AT = 1_795_300_265_000L;

    @TempDir
    Path tempDir;

    @Test
    void statesFollowTheSellCyclesOrderOfChecks() {
        assertEquals(TerminalState.RESERVED, TerminalState.of(true, false, false, true, false));
        assertEquals(TerminalState.STOPPED, TerminalState.of(false, false, true, false, true));
        assertEquals(TerminalState.OWNER_OFFLINE, TerminalState.of(false, true, false, true, false));
        assertEquals(TerminalState.PAUSED, TerminalState.of(false, true, true, true, false));
        assertEquals(TerminalState.CLAIM_BLOCKED, TerminalState.of(false, true, true, false, false));
        assertEquals(TerminalState.READY, TerminalState.of(false, true, true, false, true));
    }

    @Test
    void readyMatchesTheSellCyclesOwnRule() {
        for (boolean online : new boolean[]{true, false}) {
            for (boolean paused : new boolean[]{true, false}) {
                boolean ready = TerminalState.of(false, true, online, paused, true) == TerminalState.READY;
                assertEquals(TerminalSellCycle.shouldSell(online, paused, false), ready, online + "/" + paused);
            }
        }
    }

    @Test
    void aSnapshotBecomesOneCsvRowWithEveryStateCounted() {
        CensusSnapshot snapshot = new CensusSnapshot(AT, 4, 1, 900, 9, 3,
                Map.of(TerminalState.READY, 5, TerminalState.OWNER_OFFLINE, 2, TerminalState.RESERVED, 1), 2);

        assertEquals(8, snapshot.terminals());
        assertEquals(0, snapshot.count(TerminalState.PAUSED));
        assertEquals("2026-11-21T22:31:05Z,4,1,900,9,3,8,5,2,2,0,0,0,1", snapshot.csvRow());
        assertEquals(CensusSnapshot.CSV_HEADER.split(",").length, snapshot.csvRow().split(",").length);
        assertEquals("Terminal census: 8 loaded in 3 chunk(s) (900 loaded, 9 forced); ready 5 (owner AFK 2),"
                + " owner offline 2, paused 0, claim blocked 0, stopped 0, reserved 1; players 4 (AFK 1)", snapshot.summary());
    }

    @Test
    void anEmptyServerHasZeros() {
        CensusSnapshot snapshot = new CensusSnapshot(AT, 0, 0, 0, 0, 0, Map.of(), 0);

        assertEquals("2026-11-21T22:31:05Z,0,0,0,0,0,0,0,0,0,0,0,0,0", snapshot.csvRow());
    }

    @Test
    void afkStartsAtFiveIdleMinutes() {
        assertFalse(TerminalCensus.isAfk(Duration.ofMinutes(5).minusSeconds(1)));
        assertTrue(TerminalCensus.isAfk(Duration.ofMinutes(5)));
        assertEquals(6000L, TerminalCensus.INTERVAL_TICKS);
    }

    @Test
    void filesAreNamedByUtcDay() {
        assertEquals(tempDir.resolve("terminals-2026-11-21.csv"), TerminalCensus.file(tempDir, AT));
        assertEquals(tempDir.resolve("terminals-2026-11-22.csv"), TerminalCensus.file(tempDir, AT + 2 * 3_600_000L));
    }
}
