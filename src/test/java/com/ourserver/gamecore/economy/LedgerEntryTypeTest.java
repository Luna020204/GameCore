package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LedgerEntryTypeTest {

    // The rows the V2 migration seeds into ledger_entry_types: (type, has_from, has_to).
    @Test
    void shapesMatchTheTypesTheDatabaseIsSeededWith() {
        assertEquals(List.of(LedgerEntryType.MINT, LedgerEntryType.SINK, LedgerEntryType.TRANSFER),
                List.of(LedgerEntryType.values()));
        assertShape(LedgerEntryType.MINT, false, true);
        assertShape(LedgerEntryType.SINK, true, false);
        assertShape(LedgerEntryType.TRANSFER, true, true);
    }

    @Test
    void everyTypeHasAtLeastOneSideAndAnUpperCaseCode() {
        for (LedgerEntryType type : LedgerEntryType.values()) {
            assertTrue(type.hasFrom() || type.hasTo(), type + " has no side");
            assertTrue(type.code().matches("[A-Z_]{1,32}"), type.code());
        }
    }

    @Test
    void codesAreLookedUpExactly() {
        assertEquals(Optional.of(LedgerEntryType.TRANSFER), LedgerEntryType.fromCode("TRANSFER"));
        assertEquals(Optional.empty(), LedgerEntryType.fromCode("transfer"));
        assertEquals(Optional.empty(), LedgerEntryType.fromCode("FEE"));
        assertEquals(Optional.empty(), LedgerEntryType.fromCode(""));
        assertThrows(NullPointerException.class, () -> LedgerEntryType.fromCode(null));
    }

    private static void assertShape(LedgerEntryType type, boolean hasFrom, boolean hasTo) {
        assertEquals(hasFrom, type.hasFrom(), type + " hasFrom");
        assertEquals(hasTo, type.hasTo(), type + " hasTo");
    }
}
