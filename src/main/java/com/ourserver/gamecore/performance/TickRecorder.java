package com.ourserver.gamecore.performance;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

/**
 * Sums ticks into UTC minutes and keeps the last {@link #KEPT_MINUTES} finished ones. No Paper API:
 * the monitor feeds it from the tick event. Not thread-safe; used only on the main thread.
 */
public final class TickRecorder {

    /** A tick that takes longer than this leaves less than 20 ticks per second. */
    public static final double TICK_BUDGET_MILLIS = 50.0;
    /** Finished minutes kept in memory for {@code /gcperf}. */
    public static final int KEPT_MINUTES = 60;
    private static final long MINUTE_MILLIS = 60_000L;

    private final double stallMillis;
    private final Deque<TickMinute> finished = new ArrayDeque<>();
    private long currentStart = Long.MIN_VALUE;
    // When watching began inside the current minute: after its start only for the minute the server started in.
    private long watchedFrom;
    private int ticks;
    private double total;
    private double max;
    private int slow;
    private int stalls;
    private int players;

    public TickRecorder(double stallMillis) {
        if (!(stallMillis > TICK_BUDGET_MILLIS)) {
            throw new IllegalArgumentException("The stall threshold must be above " + TICK_BUDGET_MILLIS + " ms, got " + stallMillis);
        }
        this.stallMillis = stallMillis;
    }

    /** Whether a tick of this length counts as a main-thread stall. */
    public boolean isStall(double millis) {
        return millis >= stallMillis;
    }

    /**
     * Adds one tick that ended at {@code now}. Returns the previous minute when this tick is the first
     * of a new one. A clock that goes backwards keeps adding to the current minute.
     */
    public Optional<TickMinute> record(double millis, long now, int playersOnline) {
        if (!(millis >= 0) || Double.isInfinite(millis)) {
            throw new IllegalArgumentException("A tick lasts 0 ms or more, got " + millis);
        }
        long start = Math.floorDiv(now, MINUTE_MILLIS) * MINUTE_MILLIS;
        Optional<TickMinute> done = Optional.empty();
        if (currentStart == Long.MIN_VALUE) {
            currentStart = start;
            // This tick ran for millis before it ended at now, so watching began then.
            watchedFrom = Math.max(start, now - (long) millis);
        } else if (start > currentStart) {
            TickMinute minute = current();
            finished.addLast(minute);
            while (finished.size() > KEPT_MINUTES) {
                finished.removeFirst();
            }
            done = Optional.of(minute);
            currentStart = start;
            watchedFrom = start;
            ticks = 0;
            total = 0;
            max = 0;
            slow = 0;
            stalls = 0;
            players = 0;
        }
        ticks++;
        total += millis;
        max = Math.max(max, millis);
        if (millis > TICK_BUDGET_MILLIS) {
            slow++;
        }
        if (isStall(millis)) {
            stalls++;
        }
        players = Math.max(players, playersOnline);
        return done;
    }

    /** The minute in progress, or empty before the first tick. */
    public Optional<TickMinute> inProgress() {
        return currentStart == Long.MIN_VALUE ? Optional.empty() : Optional.of(current());
    }

    /** Up to {@code count} finished minutes, newest first. */
    public List<TickMinute> recent(int count) {
        List<TickMinute> recent = new ArrayList<>();
        var newestFirst = finished.descendingIterator();
        while (newestFirst.hasNext() && recent.size() < count) {
            recent.add(newestFirst.next());
        }
        return recent;
    }

    private TickMinute current() {
        double covered = (currentStart + MINUTE_MILLIS - watchedFrom) / 1000.0;
        return new TickMinute(currentStart, covered, ticks, total, max, slow, stalls, players);
    }
}
