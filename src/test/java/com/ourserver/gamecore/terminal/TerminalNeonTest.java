package com.ourserver.gamecore.terminal;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which screen a terminal shows, from what is in it and whether it could sell. */
class TerminalNeonTest {

    private static final TerminalNeon.Status EMPTY = new TerminalNeon.Status(TerminalNeon.Stock.EMPTY, true, false);
    private static final TerminalNeon.Status SELLABLE = new TerminalNeon.Status(TerminalNeon.Stock.SELLABLE, true, false);
    private static final TerminalNeon.Status UNSELLABLE = new TerminalNeon.Status(TerminalNeon.Stock.UNSELLABLE, true, false);

    @Test
    void anEmptyTerminalSaysSellInMint() {
        assertEquals(TerminalNeon.State.IDLE, TerminalNeon.state(false, EMPTY));
        assertEquals(TerminalNeon.Display.SELL, TerminalNeon.state(false, EMPTY).display());
        assertEquals(0x66F5C5, TerminalNeon.Display.SELL.rgb());
    }

    @Test
    void sellableStockWaitingForTheCycleSaysWorkInCyan() {
        assertEquals(TerminalNeon.Display.WORK, TerminalNeon.state(false, SELLABLE).display());
        assertEquals(0x59DFFF, TerminalNeon.Display.WORK.rgb());
    }

    @Test
    void aPaidSaleSaysSoldInRedWhateverIsLeft() {
        for (TerminalNeon.Status status : List.of(EMPTY, SELLABLE, UNSELLABLE)) {
            assertEquals(TerminalNeon.Display.SOLD, TerminalNeon.state(true, status).display());
        }
        assertEquals(0xFF4545, TerminalNeon.Display.SOLD.rgb(), "red means a sale went through");
        assertEquals("SOLD!", TerminalNeon.Display.SOLD.text());
    }

    @Test
    void onlyStockTheServerDoesNotBuySaysNoPriceInAmber() {
        assertEquals(TerminalNeon.Display.NO_PRICE, TerminalNeon.state(false, UNSELLABLE).display());
        assertEquals(0xFFBF69, TerminalNeon.Display.NO_PRICE.rgb());
    }

    @Test
    void mixedStockCountsAsSellable() {
        assertEquals(TerminalNeon.Stock.SELLABLE, TerminalNeon.stock(List.of("dirt", "bone_meal", "stone"), "bone_meal"::equals));
        assertEquals(TerminalNeon.Stock.UNSELLABLE, TerminalNeon.stock(List.of("dirt", "stone"), "bone_meal"::equals));
        assertEquals(TerminalNeon.Stock.EMPTY, TerminalNeon.stock(List.of(), "bone_meal"::equals));
        assertEquals(TerminalNeon.Stock.EMPTY, TerminalNeon.stock(Arrays.asList(null, null), "bone_meal"::equals), "empty slots");
    }

    @Test
    void aTerminalThatCannotSellNeverLooksLikeItIsWorking() {
        TerminalNeon.Status blocked = new TerminalNeon.Status(TerminalNeon.Stock.SELLABLE, false, false);

        assertEquals(TerminalNeon.State.BLOCKED, TerminalNeon.state(false, blocked), "owner offline, paused, claim gone or sales stopped");
        assertEquals(TerminalNeon.Display.SELL, TerminalNeon.State.BLOCKED.display(), "the idle screen, not WORK");
        assertEquals(TerminalNeon.Display.NO_PRICE,
                TerminalNeon.state(false, new TerminalNeon.Status(TerminalNeon.Stock.UNSELLABLE, false, false)).display());
    }

    @Test
    void aReservedSaleIsStillWork() {
        assertEquals(TerminalNeon.Display.WORK,
                TerminalNeon.state(false, new TerminalNeon.Status(TerminalNeon.Stock.SELLABLE, false, true)).display(),
                "waiting for the ledger even if the owner just left");
    }

    @Test
    void onlyASavedSaleThatPaidSomethingShowsSold() {
        assertTrue(TerminalNeon.announcesSale(true, OptionalLong.of(1)));
        assertFalse(TerminalNeon.announcesSale(true, OptionalLong.empty()), "rejected or failed: no ledger entry");
        assertFalse(TerminalNeon.announcesSale(true, OptionalLong.of(0)), "nothing paid");
        assertFalse(TerminalNeon.announcesSale(false, OptionalLong.of(500)), "the barrel was not saved without the stock");
    }

    @Test
    void everyScreenHasItsOwnModelAndTheIdleOneKeepsTheFirstKey() {
        assertEquals(TerminalModel.NEON_KEY, TerminalNeon.Display.SELL.modelKey(), "terminals placed before this still work");
        assertEquals(4, Arrays.stream(TerminalNeon.Display.values()).map(TerminalNeon.Display::modelKey).distinct().count());
        assertEquals(40, TerminalNeon.SOLD_TICKS, "two seconds");
    }
}
