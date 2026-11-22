package com.ourserver.gamecore.performance;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * One UTC minute of server ticks (GDD 9.5: TPS and main-thread stalls).
 *
 * @param start      the minute's first millisecond, UTC epoch milliseconds
 * @param coveredSeconds how much of the minute was watched: 60, or less for the minute the server started in
 * @param ticks      ticks that ended in the minute
 * @param totalMillis their summed duration
 * @param maxMillis  the longest one
 * @param slowTicks  ticks longer than {@link TickRecorder#TICK_BUDGET_MILLIS}, which lower the TPS
 * @param stalls     ticks at or above the stall threshold
 * @param maxPlayers the most players online at the end of a tick
 */
public record TickMinute(long start, double coveredSeconds, int ticks, double totalMillis, double maxMillis, int slowTicks, int stalls,
                         int maxPlayers) {

    static final String CSV_HEADER = "minute_utc,ticks,tps,avg_ms,max_ms,slow_ticks,stalls,max_players";
    private static final DateTimeFormatter MINUTE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter CLOCK =
            DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).withZone(ZoneOffset.UTC);

    /** Average tick duration, or 0 for a minute with no ticks. */
    public double averageMillis() {
        return ticks == 0 ? 0 : totalMillis / ticks;
    }

    /**
     * Ticks per second over the part of the minute that was watched, at most 20. Lower for a minute
     * that is not over yet.
     */
    public double tps() {
        return coveredSeconds <= 0 ? 0 : Math.min(20.0, ticks / coveredSeconds);
    }

    /** One CSV row in {@link #CSV_HEADER} order; only numbers and a fixed time format, so nothing needs quoting. */
    String csvRow() {
        return MINUTE.format(Instant.ofEpochMilli(start)) + "," + ticks + "," + format(tps()) + ","
                + format(averageMillis()) + "," + format(maxMillis) + "," + slowTicks + "," + stalls + "," + maxPlayers;
    }

    /** {@code HH:mm} in UTC, for chat. */
    String clock() {
        return CLOCK.format(Instant.ofEpochMilli(start));
    }

    static String format(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
