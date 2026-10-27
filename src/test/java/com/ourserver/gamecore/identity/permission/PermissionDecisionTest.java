package com.ourserver.gamecore.identity.permission;

import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PermissionDecisionTest {

    private static final DenialReason REASON = new DenialReason("test.not_owner");
    private static final Component MESSAGE = Component.text("Not yours.");

    @Test
    void allowIsShared() {
        assertSame(PermissionDecision.allow(), PermissionDecision.allow());
        assertTrue(PermissionDecision.allow().allowed());
    }

    @Test
    void denyKeepsItsReasonAndMessage() {
        PermissionDecision.Deny deny = PermissionDecision.deny(REASON, MESSAGE);

        assertFalse(deny.allowed());
        assertSame(REASON, deny.reason());
        assertSame(MESSAGE, deny.message());
        assertEquals(new PermissionDecision.Deny(REASON, MESSAGE), deny);
    }

    @Test
    void denyNeedsAReasonAndAMessage() {
        assertThrows(NullPointerException.class, () -> PermissionDecision.deny(null, MESSAGE));
        assertThrows(NullPointerException.class, () -> PermissionDecision.deny(REASON, null));
        assertThrows(NullPointerException.class, () -> new PermissionDecision.Deny(null, null));
    }

    @Test
    void decisionsCanBeSwitchedOverExhaustively() {
        assertEquals("allow", describe(PermissionDecision.allow()));
        assertEquals("deny test.not_owner", describe(PermissionDecision.deny(REASON, MESSAGE)));
    }

    private static String describe(PermissionDecision decision) {
        // No default branch: the compiler checks every kind of decision is handled.
        return switch (decision) {
            case PermissionDecision.Allow allow -> "allow";
            case PermissionDecision.Deny deny -> "deny " + deny.reason().code();
        };
    }
}
