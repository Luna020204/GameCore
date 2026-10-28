package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TransactionIdTest {

    private static final UUID OWNER = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

    @ParameterizedTest
    @ValueSource(strings = {"a", "sell:123", "claim.purchase:42", "abc-def_ghi.jkl:0", "123e4567-e89b-12d3-a456-426614174000"})
    void callerIdsInTheFormatAreAccepted(String value) {
        TransactionId id = TransactionId.of(value);

        assertEquals(value, id.value());
        assertFalse(id.isSystem());
    }

    @Test
    void lengthIsOneToSixtyFour() {
        TransactionId.of("a".repeat(64));

        assertThrows(IllegalArgumentException.class, () -> TransactionId.of(""));
        assertThrows(IllegalArgumentException.class, () -> TransactionId.of("a".repeat(65)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ABC", "a b", "a/b", "a\nb", "한글", "a+b", "a#b", " a"})
    void otherCharactersAreRefused(String value) {
        assertThrows(IllegalArgumentException.class, () -> TransactionId.of(value));
    }

    @ParameterizedTest
    @ValueSource(strings = {"sys:", "sys:wallet-init:123e4567-e89b-12d3-a456-426614174000", "sys:anything"})
    void callersCannotUseTheSystemPrefix(String value) {
        assertThrows(IllegalArgumentException.class, () -> TransactionId.of(value));
    }

    @Test
    void theSystemPrefixIsOnlyTheExactStart() {
        assertFalse(TransactionId.of("system:1").isSystem());
        assertFalse(TransactionId.of("x.sys:1").isSystem());
    }

    @Test
    void nullIsRefused() {
        assertThrows(NullPointerException.class, () -> TransactionId.of(null));
        assertThrows(NullPointerException.class, () -> TransactionId.walletInit(null));
    }

    @Test
    void randomIdsAreValidCallerIdsAndDistinct() {
        Set<TransactionId> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            TransactionId id = TransactionId.random();
            assertEquals(id, TransactionId.of(id.value()));
            assertTrue(seen.add(id));
        }
    }

    @Test
    void walletInitIdIsASystemIdPerOwner() {
        TransactionId id = TransactionId.walletInit(OWNER);

        assertEquals("sys:wallet-init:123e4567-e89b-12d3-a456-426614174000", id.value());
        assertTrue(id.isSystem());
        assertTrue(id.value().length() <= TransactionId.MAX_LENGTH);
        assertEquals(id, TransactionId.walletInit(OWNER));
        assertNotEquals(id, TransactionId.walletInit(UUID.randomUUID()));
    }

    @Test
    void storedIdsOnlyCheckTheDatabaseLimits() {
        assertEquals("sys:wallet-init:x", TransactionId.stored("sys:wallet-init:x").value());
        assertEquals("Legacy ID", TransactionId.stored("Legacy ID").value());

        assertThrows(IllegalArgumentException.class, () -> TransactionId.stored(""));
        assertThrows(IllegalArgumentException.class, () -> TransactionId.stored("a".repeat(65)));
    }

    @Test
    void equalityIsByValue() {
        assertEquals(TransactionId.of("a:1"), TransactionId.stored("a:1"));
        assertEquals(TransactionId.of("a:1").hashCode(), TransactionId.stored("a:1").hashCode());
        assertNotEquals(TransactionId.of("a:1"), TransactionId.of("a:2"));
        assertEquals("a:1", TransactionId.of("a:1").toString());
    }
}
