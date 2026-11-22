package com.ourserver.gamecore.playtest;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.OptionalLong;
import java.util.StringJoiner;

/** Text forms of the playtest report: elapsed times for chat and a CSV file for analysis. */
public final class PlaytestReportFormat {

    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneOffset.UTC);

    private PlaytestReportFormat() {
    }

    /** "+45s", "+12m", "+2h 05m" or "+3d 4h". */
    public static String elapsed(long millis) {
        long seconds = Math.max(0, millis) / 1000;
        if (seconds < 60) {
            return "+" + seconds + "s";
        }
        long minutes = seconds / 60;
        if (minutes < 60) {
            return "+" + minutes + "m";
        }
        long hours = minutes / 60;
        if (hours < 24) {
            return String.format("+%dh %02dm", hours, minutes % 60);
        }
        return "+" + hours / 24 + "d " + hours % 24 + "h";
    }

    /** First join as "MM-dd HH:mm UTC". */
    public static String joined(long epochMillis) {
        return UTC.format(Instant.ofEpochMilli(epochMillis)) + " UTC";
    }

    /**
     * One header line, then one line per player: UUID, name, first join (ISO-8601 UTC), and for each
     * milestone the whole minutes after first join, empty if not reached.
     */
    public static String csv(List<PlaytestRow> rows) {
        StringBuilder out = new StringBuilder();
        StringJoiner header = new StringJoiner(",");
        header.add("player_uuid").add("name").add("first_join_utc");
        for (PlaytestMilestone milestone : PlaytestMilestone.values()) {
            header.add(milestone.code() + "_min");
        }
        out.append(header).append('\n');
        for (PlaytestRow row : rows) {
            StringJoiner line = new StringJoiner(",");
            line.add(row.player().toString()).add(cell(row.name()))
                    .add(Instant.ofEpochMilli(row.firstSeenAt()).toString());
            for (PlaytestMilestone milestone : PlaytestMilestone.values()) {
                OptionalLong elapsed = row.elapsed(milestone);
                line.add(elapsed.isPresent() ? Long.toString(elapsed.getAsLong() / 60_000) : "");
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    // Quotes a text cell, and keeps a spreadsheet from reading it as a formula.
    static String cell(String text) {
        String safe = !text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0 ? "'" + text : text;
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }
}
