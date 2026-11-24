package com.ourserver.gamecore.command;

import com.ourserver.gamecore.economy.MarketPrice;
import com.ourserver.gamecore.economy.MarketResource;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GC-206: what /market shows, and what it keeps hidden. */
class MarketCommandTest {

    private static final MarketPrice IRON_DOWN =
            new MarketPrice(MarketResource.IRON, new BigDecimal("150"), new BigDecimal("300"));
    private static final MarketPrice BONE_UP =
            new MarketPrice(MarketResource.BONE_MEAL, new BigDecimal("4"), new BigDecimal("3.5"));

    @Test
    void anUnknownChangeIsADash() {
        MarketPrice unknown = new MarketPrice(MarketResource.IRON, new BigDecimal("150"), new BigDecimal("300"), false);

        assertEquals("-", MarketCommand.changeText(unknown));
        assertEquals(List.of("Server buy prices (price per item, 24h change)", "- iron: $1.50 -",
                        "Prices fall as more is sold and recover as sales age past 24 hours.",
                        "Each price is for the next item. A sale pays its total, rounded down to the cent."),
                List.of(PlainTextComponentSerializer.plainText().serialize(MarketCommand.board(List.of(unknown))).split("\n")));
    }

    @Test
    void changeTextHasASignAndTwoDecimals() {
        assertEquals("-50.00%", MarketCommand.changeText(IRON_DOWN));
        assertEquals("+14.29%", MarketCommand.changeText(BONE_UP));
        assertEquals("0.00%", MarketCommand.changeText(
                new MarketPrice(MarketResource.GOLD, new BigDecimal("600"), new BigDecimal("600"))));
    }

    @Test
    void theBoardShowsPriceTrendAndChangeButNoVolume() {
        String text = PlainTextComponentSerializer.plainText().serialize(MarketCommand.board(List.of(IRON_DOWN, BONE_UP)));

        assertTrue(text.contains("iron: $1.50 ▼ -50.00%"), text);
        assertTrue(text.contains("bone meal: $0.04 ▲ +14.29%"), text);
        assertFalse(text.contains("100000") || text.contains("threshold"), text);
    }
}
