package com.ourserver.gamecore.performance;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tick minutes, stalls, the CSV rows and the /gcperf text, without a server. */
class TickRecorderTest {

    // 2026-11-21T22:31:00Z
    private static final long MINUTE = 1_795_300_260_000L;

    @TempDir
    Path tempDir;

    @Test
    void ticksInOneMinuteAreSummedAndTheNextMinuteClosesIt() {
        TickRecorder recorder = new TickRecorder(1000);

        assertEquals(Optional.empty(), recorder.record(10, MINUTE + 5, 1));
        assertEquals(Optional.empty(), recorder.record(60, MINUTE + 30_000, 3));
        assertEquals(Optional.empty(), recorder.record(1500, MINUTE + 59_999, 2));
        TickMinute done = recorder.record(5, MINUTE + 60_000, 0).orElseThrow();

        assertEquals(new TickMinute(MINUTE, 60, 3, 1570, 1500, 2, 1, 3), done);
        assertEquals(List.of(done), recorder.recent(10));
        assertEquals(new TickMinute(MINUTE + 60_000, 60, 1, 5, 5, 0, 0, 0), recorder.inProgress().orElseThrow());
    }

    @Test
    void theMinuteTheServerStartedInIsMeasuredOnlyFromItsFirstTick() {
        TickRecorder recorder = new TickRecorder(1000);
        for (int i = 0; i < 600; i++) {
            recorder.record(0.5, MINUTE + 30_000 + i * 50L, 0);
        }

        TickMinute first = recorder.record(0.5, MINUTE + 60_000, 0).orElseThrow();

        assertEquals(30.0, first.coveredSeconds());
        assertEquals(20.0, first.tps());
        assertEquals(60.0, recorder.inProgress().orElseThrow().coveredSeconds());
    }

    @Test
    void theStallThresholdIsInclusiveAndMustBeAboveOneTick() {
        TickRecorder recorder = new TickRecorder(1000);

        assertTrue(recorder.isStall(1000));
        assertFalse(recorder.isStall(999.9));
        assertThrows(IllegalArgumentException.class, () -> new TickRecorder(50));
        assertThrows(IllegalArgumentException.class, () -> recorder.record(-1, MINUTE, 0));
        assertThrows(IllegalArgumentException.class, () -> recorder.record(Double.NaN, MINUTE, 0));
    }

    @Test
    void onlyTheLastHourIsKeptNewestFirst() {
        TickRecorder recorder = new TickRecorder(1000);
        for (int i = 0; i <= TickRecorder.KEPT_MINUTES + 5; i++) {
            recorder.record(i, MINUTE + i * 60_000L, 0);
        }

        List<TickMinute> recent = recorder.recent(1000);

        assertEquals(TickRecorder.KEPT_MINUTES, recent.size());
        assertEquals(MINUTE + (TickRecorder.KEPT_MINUTES + 4) * 60_000L, recent.getFirst().start());
        assertEquals(3, recorder.recent(3).size());
    }

    @Test
    void aClockThatGoesBackKeepsTheCurrentMinute() {
        TickRecorder recorder = new TickRecorder(1000);
        recorder.record(1, MINUTE + 60_000, 0);

        assertEquals(Optional.empty(), recorder.record(1, MINUTE, 0));
        assertEquals(2, recorder.inProgress().orElseThrow().ticks());
    }

    @Test
    void aMinuteBecomesOneCsvRowAndTpsIsCappedAtTwenty() {
        TickMinute full = new TickMinute(MINUTE, 60, 1200, 3840, 48, 0, 0, 4);
        TickMinute lagging = new TickMinute(MINUTE, 60, 900, 54000, 1200, 300, 1, 7);

        assertEquals("2026-11-21T22:31Z,1200,20.0,3.2,48.0,0,0,4", full.csvRow());
        assertEquals("2026-11-21T22:31Z,900,15.0,60.0,1200.0,300,1,7", lagging.csvRow());
        assertEquals(20.0, new TickMinute(MINUTE, 60, 1300, 0, 0, 0, 0, 0).tps());
        assertEquals(0.0, new TickMinute(MINUTE, 60, 0, 0, 0, 0, 0, 0).averageMillis());
    }

    @Test
    void filesAreNamedByTheUtcDayOfTheMinute() {
        assertEquals(tempDir.resolve("ticks-2026-11-21.csv"), TickMonitor.file(tempDir, MINUTE));
        assertEquals(tempDir.resolve("ticks-2026-11-22.csv"), TickMonitor.file(tempDir, MINUTE + 2 * 3_600_000L));
    }

    @Test
    void minutesAreAppendedUnderOneHeaderPerDay() throws Exception {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> null);
        TickMonitor monitor = new TickMonitor(plugin, tempDir, new PerformanceSettings(1000));

        monitor.write(new TickMinute(MINUTE, 60, 1200, 3840, 48, 0, 0, 4));
        monitor.write(new TickMinute(MINUTE + 60_000, 60, 1199, 3600, 51, 1, 0, 4));

        assertEquals(List.of(TickMinute.CSV_HEADER,
                        "2026-11-21T22:31Z,1200,20.0,3.2,48.0,0,0,4",
                        "2026-11-21T22:32Z,1199,20.0,3.0,51.0,1,0,4"),
                Files.readAllLines(tempDir.resolve(TickMonitor.FOLDER).resolve("ticks-2026-11-21.csv")));
    }

    @Test
    void theReportShowsTheRunningMinuteThenFinishedOnes() {
        String text = PlainTextComponentSerializer.plainText().serialize(PerformanceCommand.report(
                Optional.of(new TickMinute(MINUTE + 60_000, 60, 300, 900, 20, 0, 0, 2)),
                List.of(new TickMinute(MINUTE, 60, 900, 54000, 1200, 300, 1, 7)), 1000));

        assertEquals(List.of(
                "Server ticks (UTC, newest first; a stall is a tick of 1000 ms or more)",
                "22:32 (now) TPS - avg 3.0 ms, max 20.0 ms, slow 0, stalls 0, players 2",
                "22:31 TPS 15.0 avg 60.0 ms, max 1200.0 ms, slow 300, stalls 1, players 7"), List.of(text.split("\n")));
        assertEquals("Server ticks (UTC, newest first; a stall is a tick of 1000 ms or more)\nNo ticks recorded yet.",
                PlainTextComponentSerializer.plainText().serialize(PerformanceCommand.report(Optional.empty(), List.of(), 1000)));
    }

    @Test
    void settingsDefaultWhenMissingAndRejectBadValues() {
        assertEquals(1000, PerformanceSettings.parse(null).stallMillis());
        assertEquals(250, PerformanceSettings.parse(250).stallMillis());
        assertEquals(60_000, PerformanceSettings.parse(60_000L).stallMillis());
        assertThrows(IllegalArgumentException.class, () -> PerformanceSettings.parse(99));
        assertThrows(IllegalArgumentException.class, () -> PerformanceSettings.parse(60_001));
        assertThrows(IllegalArgumentException.class, () -> PerformanceSettings.parse(1.5));
        assertThrows(IllegalArgumentException.class, () -> PerformanceSettings.parse("1000"));
    }

    @Test
    void theBundledConfigHasTheDefault() throws Exception {
        String config = Files.readString(Path.of("src/main/resources/config.yml"));

        assertTrue(config.contains("performance:\n  # "), "performance section");
        assertTrue(config.contains("\n  stall-ms: " + PerformanceSettings.DEFAULT_STALL_MILLIS + "\n"));
    }
}
