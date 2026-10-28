package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LedgerEntryTest {

    private static final UUID A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final TransactionId ID = TransactionId.of("test:1");
    private static final Reason REASON = Reason.of("test.reason");
    private static final Money TEN = Money.ofMinor(10);

    @Test
    void entriesOfEachKnownTypeAreAccepted() {
        LedgerEntry mint = entry("MINT", null, A, 10, null, 10L);
        LedgerEntry sink = entry("SINK", A, null, 10, 0L, null);
        LedgerEntry transfer = entry("TRANSFER", A, B, 10, 0L, 10L);

        assertEquals(Optional.of(LedgerEntryType.MINT), mint.type().known());
        assertEquals(Optional.of(A), sink.from());
        assertEquals(OptionalLong.of(10), transfer.toBalanceAfter());
    }

    @Test
    void sidesMustMatchAKnownType() {
        assertThrows(IllegalArgumentException.class, () -> entry("MINT", A, B, 10, 0L, 10L));
        assertThrows(IllegalArgumentException.class, () -> entry("SINK", null, A, 10, null, 10L));
        assertThrows(IllegalArgumentException.class, () -> entry("TRANSFER", A, null, 10, 0L, null));
        assertThrows(IllegalArgumentException.class, () -> entry("TRANSFER", null, B, 10, null, 10L));
    }

    @Test
    void unknownTypesAreReadWithOnlyTheGeneralRules() {
        LedgerEntry fee = entry("FEE", A, null, 10, 0L, null);
        LedgerEntry future = entry("ESCROW_RELEASE", null, B, 10, null, 10L);

        assertEquals("FEE", fee.type().code());
        assertEquals(Optional.empty(), fee.type().known());
        assertEquals(Optional.empty(), future.type().known());
        // The general rules still apply to unknown types.
        assertThrows(IllegalArgumentException.class, () -> entry("FEE", null, null, 10, null, null));
        assertThrows(IllegalArgumentException.class, () -> entry("FEE", A, A, 10, 0L, 0L));
    }

    @Test
    void generalRulesAreEnforced() {
        // Zero amount.
        assertThrows(IllegalArgumentException.class, () -> entry("MINT", null, A, 0, null, 0L));
        // Transfer to self.
        assertThrows(IllegalArgumentException.class, () -> entry("TRANSFER", A, A, 10, 0L, 10L));
        // Balance after present without the side, or missing with it.
        assertThrows(IllegalArgumentException.class, () -> entry("MINT", null, A, 10, 5L, 10L));
        assertThrows(IllegalArgumentException.class, () -> entry("MINT", null, A, 10, null, null));
        assertThrows(IllegalArgumentException.class, () -> entry("SINK", A, null, 10, null, null));
        // Balance after out of range.
        assertThrows(IllegalArgumentException.class, () -> entry("MINT", null, A, 10, null, -1L));
        assertThrows(IllegalArgumentException.class, () -> entry("MINT", null, A, 10, null, Money.MAX_MINOR + 1));
        // Entry ID.
        assertThrows(IllegalArgumentException.class, () -> new LedgerEntry(0, ID, new LedgerTypeCode("MINT"),
                Optional.empty(), Optional.of(A), TEN, REASON, OptionalLong.empty(), OptionalLong.of(10), 1));
    }

    @Test
    void nullsAreRefused() {
        assertThrows(NullPointerException.class, () -> new LedgerEntry(1, null, new LedgerTypeCode("MINT"),
                Optional.empty(), Optional.of(A), TEN, REASON, OptionalLong.empty(), OptionalLong.of(10), 1));
        assertThrows(NullPointerException.class, () -> new LedgerEntry(1, ID, null,
                Optional.empty(), Optional.of(A), TEN, REASON, OptionalLong.empty(), OptionalLong.of(10), 1));
        assertThrows(NullPointerException.class, () -> new LedgerEntry(1, ID, new LedgerTypeCode("MINT"),
                null, Optional.of(A), TEN, REASON, OptionalLong.empty(), OptionalLong.of(10), 1));
        assertThrows(NullPointerException.class, () -> new LedgerEntry(1, ID, new LedgerTypeCode("MINT"),
                Optional.empty(), Optional.of(A), null, REASON, OptionalLong.empty(), OptionalLong.of(10), 1));
        assertThrows(NullPointerException.class, () -> new LedgerEntry(1, ID, new LedgerTypeCode("MINT"),
                Optional.empty(), Optional.of(A), TEN, null, OptionalLong.empty(), OptionalLong.of(10), 1));
    }

    @Test
    void newEntriesTakeOnlySupportedTypesAndMatchingSides() {
        NewLedgerEntry transfer = new NewLedgerEntry(ID, LedgerEntryType.TRANSFER, Optional.of(A), Optional.of(B),
                TEN, REASON, OptionalLong.of(0), OptionalLong.of(10), 1);

        assertEquals(LedgerEntryType.TRANSFER, transfer.type());
        assertThrows(IllegalArgumentException.class, () -> new NewLedgerEntry(ID, LedgerEntryType.MINT,
                Optional.of(A), Optional.of(B), TEN, REASON, OptionalLong.of(0), OptionalLong.of(10), 1));
        assertThrows(IllegalArgumentException.class, () -> new NewLedgerEntry(ID, LedgerEntryType.SINK,
                Optional.of(A), Optional.empty(), Money.ZERO, REASON, OptionalLong.of(0), OptionalLong.empty(), 1));
        assertThrows(NullPointerException.class, () -> new NewLedgerEntry(ID, null,
                Optional.of(A), Optional.empty(), TEN, REASON, OptionalLong.of(0), OptionalLong.empty(), 1));
    }

    private static LedgerEntry entry(String type, UUID from, UUID to, long amount, Long fromAfter, Long toAfter) {
        return new LedgerEntry(1, ID, new LedgerTypeCode(type), Optional.ofNullable(from), Optional.ofNullable(to),
                Money.ofMinor(amount), REASON, fromAfter == null ? OptionalLong.empty() : OptionalLong.of(fromAfter),
                toAfter == null ? OptionalLong.empty() : OptionalLong.of(toAfter), 1);
    }
}
