package com.ourserver.gamecore.terminal;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * One terminal census (GDD 6.2: record the physical chunk state and whether AFK owners are online,
 * for performance checks). Only terminals in loaded chunks exist for the server, so only they are
 * counted; a terminal in an unloaded chunk does not sell either.
 *
 * @param at              when it was taken, UTC epoch milliseconds
 * @param playersOnline   players online
 * @param playersAfk      of those, players idle for at least {@link TerminalCensus#AFK_AFTER}
 * @param loadedChunks    loaded chunks in every world
 * @param forcedChunks    of those, force-loaded chunks
 * @param terminalChunks  loaded chunks with at least one terminal
 * @param states          loaded terminals by what the sell cycle would do with them now
 * @param readyOwnersAfk  READY terminals whose online owner is AFK, so they sell while nobody plays
 */
record CensusSnapshot(long at, int playersOnline, int playersAfk, int loadedChunks, int forcedChunks,
                      int terminalChunks, Map<TerminalState, Integer> states, int readyOwnersAfk) {

    static final String CSV_HEADER = "time_utc,players,players_afk,loaded_chunks,forced_chunks,terminal_chunks,"
            + "terminals,ready,ready_owner_afk,owner_offline,paused,claim_blocked,stopped,reserved";
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);

    CensusSnapshot {
        Objects.requireNonNull(states, "states");
        Map<TerminalState, Integer> copy = new EnumMap<>(TerminalState.class);
        for (TerminalState state : TerminalState.values()) {
            copy.put(state, states.getOrDefault(state, 0));
        }
        states = Map.copyOf(copy);
    }

    int terminals() {
        return states.values().stream().mapToInt(Integer::intValue).sum();
    }

    int count(TerminalState state) {
        return states.get(state);
    }

    /** Only numbers and a fixed time format, so nothing needs quoting. */
    String csvRow() {
        return TIME.format(Instant.ofEpochMilli(at)) + "," + playersOnline + "," + playersAfk + "," + loadedChunks + ","
                + forcedChunks + "," + terminalChunks + "," + terminals() + "," + count(TerminalState.READY) + ","
                + readyOwnersAfk + "," + count(TerminalState.OWNER_OFFLINE) + "," + count(TerminalState.PAUSED) + ","
                + count(TerminalState.CLAIM_BLOCKED) + "," + count(TerminalState.STOPPED) + ","
                + count(TerminalState.RESERVED);
    }

    /** The server log line. */
    String summary() {
        return "Terminal census: " + terminals() + " loaded in " + terminalChunks + " chunk(s) (" + loadedChunks
                + " loaded, " + forcedChunks + " forced); ready " + count(TerminalState.READY)
                + " (owner AFK " + readyOwnersAfk + "), owner offline " + count(TerminalState.OWNER_OFFLINE)
                + ", paused " + count(TerminalState.PAUSED) + ", claim blocked " + count(TerminalState.CLAIM_BLOCKED)
                + ", stopped " + count(TerminalState.STOPPED) + ", reserved " + count(TerminalState.RESERVED)
                + "; players " + playersOnline + " (AFK " + playersAfk + ")";
    }

    /** What the sell cycle would do with a loaded terminal now, in the order it checks. */
    enum TerminalState {
        /** A sale is reserved and waits for its ledger outcome; it finishes even when stopped. */
        RESERVED,
        /** Admins stopped auto-selling (/gcadmin autosell stop). */
        STOPPED,
        /** The Registered Owner is offline (GDD 4.3). */
        OWNER_OFFLINE,
        /** Paused with /terminal pause. */
        PAUSED,
        /** Its claim expired or is gone (GDD 4.4). */
        CLAIM_BLOCKED,
        /** Sells on the next cycle if it holds something the server buys. */
        READY;

        static TerminalState of(boolean reserved, boolean autoSellAllowed, boolean ownerOnline, boolean paused,
                                boolean claimAllows) {
            if (reserved) {
                return RESERVED;
            }
            if (!autoSellAllowed) {
                return STOPPED;
            }
            if (!ownerOnline) {
                return OWNER_OFFLINE;
            }
            if (paused) {
                return PAUSED;
            }
            return claimAllows ? READY : CLAIM_BLOCKED;
        }
    }
}
