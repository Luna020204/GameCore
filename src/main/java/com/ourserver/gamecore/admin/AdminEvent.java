package com.ourserver.gamecore.admin;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * One logged admin action (GDD 6.2). Admin grants and resets are kept here, apart from player
 * economy activity, so tests and support work can be told from real trading.
 *
 * @param id        database id, increasing; 0 for an event not stored yet
 * @param actor     the admin, or {@code null} for the console
 * @param action    a dotted lower-case code such as {@code autosell.stop}
 * @param detail    free text for people, at most {@value #MAX_DETAIL} characters
 * @param createdAt epoch milliseconds
 */
public record AdminEvent(long id, UUID actor, String action, String detail, long createdAt) {

    public static final int MAX_ACTION = 64;
    public static final int MAX_DETAIL = 1000;

    private static final Pattern ACTION = Pattern.compile("[a-z0-9_]+(\\.[a-z0-9_]+)+");

    public AdminEvent {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(detail, "detail");
        if (action.length() > MAX_ACTION || !ACTION.matcher(action).matches()) {
            throw new IllegalArgumentException("Action must be a dotted code like \"module.action\": " + action);
        }
        if (detail.length() > MAX_DETAIL) {
            throw new IllegalArgumentException("Detail is longer than " + MAX_DETAIL + " characters");
        }
        if (createdAt < 0) {
            throw new IllegalArgumentException("createdAt must be >= 0: " + createdAt);
        }
    }

    /** Who did it, for logs and chat: the UUID, or {@code console}. */
    public String actorText() {
        return actor == null ? "console" : actor.toString();
    }
}
