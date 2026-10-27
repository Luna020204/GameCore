package com.ourserver.gamecore.identity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PlayerAccountTest {

    private static final UUID ID = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

    @Test
    void firstSeenUsesTheSameTimeForBothFields() {
        PlayerAccount account = PlayerAccount.firstSeen(ID, "Steve", 1000);

        assertEquals(new PlayerAccount(ID, "Steve", 1000, 1000), account);
    }

    @Test
    void lastSeenMayBeLaterThanFirstSeen() {
        PlayerAccount account = new PlayerAccount(ID, "Steve", 1000, 2000);

        assertEquals(2000, account.lastSeenAt());
    }

    @Test
    void lastSeenBeforeFirstSeenIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new PlayerAccount(ID, "Steve", 2000, 1999));
    }

    @Test
    void nullIdOrNameIsRefused() {
        assertThrows(NullPointerException.class, () -> new PlayerAccount(null, "Steve", 1000, 1000));
        assertThrows(NullPointerException.class, () -> new PlayerAccount(ID, null, 1000, 1000));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t", "\n "})
    void blankNameIsRefused(String name) {
        assertThrows(IllegalArgumentException.class, () -> PlayerAccount.firstSeen(ID, name, 1000));
    }

    @Test
    void nameLengthIsCountedInCharactersUpTo64() {
        PlayerAccount.firstSeen(ID, "a".repeat(64), 1000);
        // 64 characters outside the Basic Multilingual Plane are 128 UTF-16 units but 64 characters,
        // which is also how SQLite's length() counts them.
        PlayerAccount.firstSeen(ID, "😀".repeat(64), 1000);

        assertThrows(IllegalArgumentException.class, () -> PlayerAccount.firstSeen(ID, "a".repeat(65), 1000));
        assertThrows(IllegalArgumentException.class, () -> PlayerAccount.firstSeen(ID, "😀".repeat(65), 1000));
    }

    @Test
    void namesAreKeptAsGiven() {
        assertEquals(".BedrockSteve", PlayerAccount.firstSeen(ID, ".BedrockSteve", 1000).lastKnownName());
        assertEquals("steve", PlayerAccount.firstSeen(ID, "steve", 1000).lastKnownName());
    }
}
