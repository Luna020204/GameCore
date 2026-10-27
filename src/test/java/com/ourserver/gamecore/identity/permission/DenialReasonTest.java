package com.ourserver.gamecore.identity.permission;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DenialReasonTest {

    @Test
    void builtInCodes() {
        assertEquals("no_policy", DenialReason.NO_POLICY.code());
        assertEquals("check_failed", DenialReason.CHECK_FAILED.code());
        assertEquals("invalid_request", DenialReason.INVALID_REQUEST.code());
    }

    @ParameterizedTest
    @ValueSource(strings = {"denied", "claim.not_member", "terminal.owner_offline", "a1_b2.c3"})
    void wellFormedCodesAreAccepted(String code) {
        assertEquals(code, new DenialReason(code).code());
    }

    @Test
    void sixtyFourCharactersIsTheLimit() {
        new DenialReason("a".repeat(64));
        assertThrows(IllegalArgumentException.class, () -> new DenialReason("a".repeat(65)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Denied", "not member", "claim..x", ".x", "x.", "1x", "x-y", "x\n"})
    void malformedCodesAreRefused(String code) {
        assertThrows(IllegalArgumentException.class, () -> new DenialReason(code));
    }

    @Test
    void nullIsRefused() {
        assertThrows(NullPointerException.class, () -> new DenialReason(null));
    }
}
