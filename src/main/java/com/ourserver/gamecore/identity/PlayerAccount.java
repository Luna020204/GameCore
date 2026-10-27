package com.ourserver.gamecore.identity;

import java.util.Objects;
import java.util.UUID;

/**
 * A player's permanent account. The Minecraft UUID is the identity; the name is only the last one
 * the server saw and may change.
 *
 * @param id            the player's Minecraft UUID
 * @param lastKnownName the name seen at the latest login, 1 to {@value #MAX_NAME_LENGTH} characters
 * @param firstSeenAt   when the account was created, UTC epoch milliseconds; never changes afterwards
 * @param lastSeenAt    when the account was last updated at login, UTC epoch milliseconds
 */
public record PlayerAccount(UUID id, String lastKnownName, long firstSeenAt, long lastSeenAt) {

    /** Longest name stored, in characters. Minecraft names are at most 16; this leaves room for proxies. */
    public static final int MAX_NAME_LENGTH = 64;

    public PlayerAccount {
        Objects.requireNonNull(id, "id");
        checkName(lastKnownName);
        if (lastSeenAt < firstSeenAt) {
            throw new IllegalArgumentException("lastSeenAt " + lastSeenAt + " is before firstSeenAt " + firstSeenAt);
        }
    }

    /** A new account for a player seen for the first time at {@code seenAt}. */
    public static PlayerAccount firstSeen(UUID id, String name, long seenAt) {
        return new PlayerAccount(id, name, seenAt, seenAt);
    }

    /**
     * Checks a player name before it is stored.
     *
     * @throws IllegalArgumentException if the name is blank or longer than {@value #MAX_NAME_LENGTH} characters
     */
    public static String checkName(String name) {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("Player name is blank");
        }
        int length = name.codePointCount(0, name.length());
        if (length > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("Player name has " + length + " characters, the limit is "
                    + MAX_NAME_LENGTH);
        }
        return name;
    }
}
