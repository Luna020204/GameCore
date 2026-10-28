package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LedgerTypeCodeTest {

    @Test
    void knownCodesResolveToTheirType() {
        for (LedgerEntryType type : LedgerEntryType.values()) {
            LedgerTypeCode code = LedgerTypeCode.of(type);
            assertEquals(type.code(), code.code());
            assertEquals(Optional.of(type), code.known());
        }
    }

    @Test
    void unknownCodesAreKeptAsStored() {
        LedgerTypeCode fee = new LedgerTypeCode("FEE");

        assertEquals("FEE", fee.code());
        assertEquals(Optional.empty(), fee.known());
        assertEquals(Optional.empty(), new LedgerTypeCode("mint").known());
    }

    @Test
    void lengthIsOneToThirtyTwo() {
        new LedgerTypeCode("A".repeat(32));

        assertThrows(IllegalArgumentException.class, () -> new LedgerTypeCode(""));
        assertThrows(IllegalArgumentException.class, () -> new LedgerTypeCode("A".repeat(33)));
        assertThrows(NullPointerException.class, () -> new LedgerTypeCode(null));
        assertThrows(NullPointerException.class, () -> LedgerTypeCode.of(null));
    }
}
