package com.ourserver.gamecore.playtest;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * One player's line of the playtest report: when they first joined and when they first reached
 * each milestone (UTC epoch milliseconds).
 */
public record PlaytestRow(UUID player, String name, long firstSeenAt, Map<PlaytestMilestone, Long> reached) {

    public PlaytestRow {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(name, "name");
        EnumMap<PlaytestMilestone, Long> copy = new EnumMap<>(PlaytestMilestone.class);
        copy.putAll(Objects.requireNonNull(reached, "reached"));
        reached = Collections.unmodifiableMap(copy);
    }

    /** Milliseconds from first join to the milestone, or empty if not reached. Never negative. */
    public OptionalLong elapsed(PlaytestMilestone milestone) {
        Long at = reached.get(milestone);
        return at == null ? OptionalLong.empty() : OptionalLong.of(Math.max(0, at - firstSeenAt));
    }
}
