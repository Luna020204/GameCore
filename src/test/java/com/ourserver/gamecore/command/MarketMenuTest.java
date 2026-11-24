package com.ourserver.gamecore.command;

import com.ourserver.gamecore.economy.MarketPrice;
import com.ourserver.gamecore.economy.MarketResource;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** What each item of the /market chest view says (GDD 3.4). */
class MarketMenuTest {

    private static List<String> lore(MarketPrice price) {
        return MarketMenu.lore(price).stream().map(PlainTextComponentSerializer.plainText()::serialize).toList();
    }

    @Test
    void anItemShowsPriceTrendAndChangeButNoVolume() {
        List<String> lore = lore(new MarketPrice(MarketResource.IRON, new BigDecimal("150"), new BigDecimal("300")));

        assertEquals(List.of("Price: $1.50 per item", "24h: ▼ -50.00%",
                "Each price is for the next item. A sale pays its total, rounded down to the cent.",
                "Refreshes every 5 minutes while open."), lore);
        assertFalse(String.join(" ", lore).contains("100000"));
    }

    @Test
    void risingAndSteadyPricesHaveTheirArrows() {
        assertEquals("24h: ▲ +14.29%",
                lore(new MarketPrice(MarketResource.BONE_MEAL, new BigDecimal("4"), new BigDecimal("3.5"))).get(1));
        assertEquals("24h: - 0.00%",
                lore(new MarketPrice(MarketResource.GOLD, new BigDecimal("600"), new BigDecimal("600"))).get(1));
    }

    @Test
    void anUnknownChangeShowsADashWithoutAnArrow() {
        assertEquals("24h: -", lore(new MarketPrice(MarketResource.IRON, new BigDecimal("150"), new BigDecimal("300"), false))
                .get(1));
    }

    @Test
    void everyResourceHasAnIcon() {
        assertEquals(Material.IRON_INGOT, MarketMenu.material(MarketResource.IRON));
        assertEquals(Material.GOLD_INGOT, MarketMenu.material(MarketResource.GOLD));
        assertEquals(Material.BONE_MEAL, MarketMenu.material(MarketResource.BONE_MEAL));
        for (MarketResource resource : MarketResource.values()) {
            MarketMenu.material(resource);
        }
    }

    @Test
    void theMenuHoldsEveryResource() {
        assertEquals(true, MarketResource.values().length <= MarketMenu.SIZE);
        assertEquals(6000L, MarketMenu.REFRESH_TICKS);
    }
}
