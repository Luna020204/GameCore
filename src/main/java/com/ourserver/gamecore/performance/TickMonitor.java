package com.ourserver.gamecore.performance;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Objects;
import java.util.logging.Level;

/**
 * Watches every server tick for the playtest (GDD 9.5: TPS and main-thread stalls; 10.1: no outage
 * under 5-10 players).
 *
 * <ul>
 *   <li>A tick at or above the stall threshold is logged as a WARNING at once.</li>
 *   <li>Each finished UTC minute is appended to {@code perf/ticks-<UTC date>.csv} off the main
 *       thread, so the session can be compared with what testers reported.</li>
 *   <li>{@code /gcperf} shows the last minutes from memory ({@link PerformanceCommand}).</li>
 * </ul>
 *
 * <p>The minute still in progress when the server stops is not written.
 */
public final class TickMonitor implements Listener {

    static final String FOLDER = "perf";

    private final Plugin plugin;
    private final Path folder;
    private final TickRecorder recorder;
    private final long stallMillis;
    // Serialises the appends of async tasks, so two minutes never interleave in one file.
    private final Object fileLock = new Object();

    public TickMonitor(Plugin plugin, Path dataFolder, PerformanceSettings settings) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.folder = Objects.requireNonNull(dataFolder, "dataFolder").resolve(FOLDER);
        this.stallMillis = Objects.requireNonNull(settings, "settings").stallMillis();
        this.recorder = new TickRecorder(stallMillis);
    }

    /** The recorder behind {@code /gcperf}; main thread only. */
    TickRecorder recorder() {
        return recorder;
    }

    long stallMillis() {
        return stallMillis;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTickEnd(ServerTickEndEvent event) {
        double millis = event.getTickDuration();
        int players = plugin.getServer().getOnlinePlayers().size();
        if (recorder.isStall(millis)) {
            plugin.getLogger().warning(String.format(Locale.ROOT,
                    "Main thread stall: tick %d took %.0f ms (threshold %d ms), %d player(s) online",
                    event.getTickNumber(), millis, stallMillis, players));
        }
        recorder.record(millis, System.currentTimeMillis(), players).ifPresent(this::writeLater);
    }

    private void writeLater(TickMinute minute) {
        try {
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> write(minute));
        } catch (RuntimeException e) {
            // The plugin is disabling; that minute is not written.
        }
    }

    void write(TickMinute minute) {
        Path file = file(folder, minute.start());
        synchronized (fileLock) {
            try {
                Files.createDirectories(folder);
                boolean fresh = Files.notExists(file);
                String text = (fresh ? TickMinute.CSV_HEADER + "\n" : "") + minute.csvRow() + "\n";
                Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                plugin.getLogger().log(Level.WARNING, "Could not write tick statistics to " + file, e);
            }
        }
    }

    /** {@code perf/ticks-2026-11-21.csv}: one file per UTC day of the minute's start. */
    static Path file(Path folder, long minuteStart) {
        LocalDate day = Instant.ofEpochMilli(minuteStart).atZone(ZoneOffset.UTC).toLocalDate();
        return folder.resolve("ticks-" + day + ".csv");
    }
}
