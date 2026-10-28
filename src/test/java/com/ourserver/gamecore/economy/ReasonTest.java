package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReasonTest {

    @ParameterizedTest
    @ValueSource(strings = {"claim.purchase", "wallet.initial", "a.b", "shop_v2.sell_item", "x.y.z", "auction.fee_2"})
    void machineCodesAreAccepted(String code) {
        assertEquals(code, Reason.of(code).code());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "claim", "Claim.purchase", "claim purchase", "claim.", ".claim", "claim..purchase",
            "claim-purchase", "클레임.구매", "claim.purchase ", "Bought a claim!"})
    void anythingElseIsRefused(String code) {
        assertThrows(IllegalArgumentException.class, () -> Reason.of(code));
    }

    @Test
    void lengthIsAtMostSixtyFour() {
        String sixtyFour = "a." + "b".repeat(62);
        Reason.of(sixtyFour);

        assertThrows(IllegalArgumentException.class, () -> Reason.of(sixtyFour + "c"));
    }

    @Test
    void nullIsRefused() {
        assertThrows(NullPointerException.class, () -> Reason.of(null));
    }

    @Test
    void walletInitialIsAValidCode() {
        assertEquals(Reason.WALLET_INITIAL, Reason.of("wallet.initial"));
    }

    @Test
    void storedReasonsOnlyCheckTheDatabaseLimits() {
        assertEquals("Legacy reason", Reason.stored("Legacy reason").code());

        assertThrows(IllegalArgumentException.class, () -> Reason.stored(""));
        assertThrows(IllegalArgumentException.class, () -> Reason.stored("a".repeat(65)));
    }

    @Test
    void equalityIsByCode() {
        assertEquals(Reason.of("a.b"), Reason.stored("a.b"));
        assertEquals(Reason.of("a.b").hashCode(), Reason.stored("a.b").hashCode());
        assertNotEquals(Reason.of("a.b"), Reason.of("a.c"));
        assertEquals("a.b", Reason.of("a.b").toString());
    }
}
