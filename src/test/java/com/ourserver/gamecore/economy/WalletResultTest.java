package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WalletResultTest {

    private static final UUID OWNER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final LedgerEntry ENTRY = new LedgerEntry(1, TransactionId.of("test:1"),
            LedgerTypeCode.of(LedgerEntryType.MINT), Optional.empty(), Optional.of(OWNER), Money.ofMinor(10),
            Reason.of("test.reason"), OptionalLong.empty(), OptionalLong.of(10), 1);

    @Test
    void appliedAndAlreadyAppliedCarryTheEntry() {
        assertTrue(new WalletResult.Applied(ENTRY).applied());
        assertTrue(new WalletResult.AlreadyApplied(ENTRY).applied());
        assertEquals(ENTRY, new WalletResult.AlreadyApplied(ENTRY).entry());
    }

    @Test
    void rejectedCarriesTheReasonAndADiagnosticDetail() {
        WalletResult.Rejected rejected = new WalletResult.Rejected(RejectReason.INSUFFICIENT_FUNDS, "balance 5 < amount 10");

        assertFalse(rejected.applied());
        assertEquals(RejectReason.INSUFFICIENT_FUNDS, rejected.reason());
    }

    @Test
    void nullsAreRefused() {
        assertThrows(NullPointerException.class, () -> new WalletResult.Applied(null));
        assertThrows(NullPointerException.class, () -> new WalletResult.AlreadyApplied(null));
        assertThrows(NullPointerException.class, () -> new WalletResult.Rejected(null, "x"));
        assertThrows(NullPointerException.class, () -> new WalletResult.Rejected(RejectReason.INVALID_AMOUNT, null));
    }

    @Test
    void walletsKeepTheirTimesInOrder() {
        Wallet wallet = new Wallet(OWNER, Money.ZERO, 1, 2);

        assertEquals(Money.ZERO, wallet.balance());
        assertThrows(IllegalArgumentException.class, () -> new Wallet(OWNER, Money.ZERO, 2, 1));
        assertThrows(NullPointerException.class, () -> new Wallet(null, Money.ZERO, 1, 1));
        assertThrows(NullPointerException.class, () -> new Wallet(OWNER, null, 1, 1));
    }
}
