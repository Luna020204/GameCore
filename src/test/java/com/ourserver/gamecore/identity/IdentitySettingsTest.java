package com.ourserver.gamecore.identity;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdentitySettingsTest {

    @Test
    void wholeSecondsFromOneToThirtyAreAccepted() {
        assertEquals(Duration.ofSeconds(1), IdentitySettings.parse(1).loginTimeout());
        assertEquals(Duration.ofSeconds(5), IdentitySettings.parse(5).loginTimeout());
        assertEquals(Duration.ofSeconds(30), IdentitySettings.parse(30).loginTimeout());
        assertEquals(Duration.ofSeconds(7), IdentitySettings.parse(7L).loginTimeout());
    }

    @Test
    void outOfRangeIsRefused() {
        for (Object value : new Object[] {0, -1, 31, 3600L, Long.MAX_VALUE}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> IdentitySettings.parse(value));
            assertTrue(e.getMessage().startsWith("identity.login-timeout-seconds must be between 1 and 30"),
                    e.getMessage());
        }
    }

    @Test
    void anythingButAWholeNumberIsRefused() {
        for (Object value : new Object[] {1.5, 5.0, "5", true, null}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> IdentitySettings.parse(value));
            assertTrue(e.getMessage().startsWith("identity.login-timeout-seconds must be a whole number of seconds"),
                    e.getMessage());
        }
    }

    @Test
    void missingKeyIsNamedInTheMessage() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> IdentitySettings.parse(null));
        assertTrue(e.getMessage().endsWith("nothing (the key is missing)"), e.getMessage());
    }

    @Test
    void durationMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> new IdentitySettings(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> new IdentitySettings(Duration.ofSeconds(-1)));
        assertThrows(NullPointerException.class, () -> new IdentitySettings(null));
    }
}
