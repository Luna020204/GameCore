package com.ourserver.gamecore.market;

import com.ourserver.gamecore.economy.Money;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The server shop's fixed prices can never be bought low and sold back high. */
class ShopPricesTest {

    private static final ShopPrices SHOP = ShopPrices.of(BigDecimal.valueOf(5));

    @Test
    void everyItemIsARealItemWithAPriceAndFitsTheMenu() {
        assertEquals(ShopPrices.STOCK.size(), SHOP.prices().size());
        assertTrue(SHOP.prices().size() <= 45);
        for (String name : SHOP.prices().keySet()) {
            assertNotNull(Material.getMaterial(name), name);
        }
    }

    @Test
    void buyingCostsMoreThanTheServerEverPaysBack() {
        for (Map.Entry<String, Money> entry : SHOP.prices().entrySet()) {
            BigDecimal mostPaidMinor = BlockPrices.priceInCoins(entry.getKey()).orElseThrow()
                    .multiply(BigDecimal.valueOf(200));
            assertTrue(BigDecimal.valueOf(entry.getValue().minor()).compareTo(mostPaidMinor) > 0, entry.getKey());
        }
    }

    @Test
    void cheapBlocksCostTheMinimumAndRareOnesMore() {
        assertEquals(Money.ofMinor(5), SHOP.prices().get("COBBLESTONE"), "0.05: five times 0.01");
        assertEquals(Money.ofMinor(5), SHOP.prices().get("OAK_SLAB"), "the minimum");
        assertEquals(Money.ofMinor(20), SHOP.prices().get("OAK_LOG"), "five times 0.04");
        assertEquals(Money.ofMinor(250), SHOP.prices().get("OBSIDIAN"), "five times 0.5");
    }

    @Test
    void aMultiplierThatWouldLetPlayersResellIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> ShopPrices.of(BigDecimal.valueOf(2)));
        assertEquals(0, ShopPrices.from(Map.<String, Object>of(ShopPrices.ENABLED_KEY, false)::get).prices().size());
    }

    @Test
    void clicksBuyOneSixteenOrAStack() {
        assertEquals(1, ShopCommand.amount(ClickType.LEFT));
        assertEquals(16, ShopCommand.amount(ClickType.RIGHT));
        assertEquals(64, ShopCommand.amount(ClickType.SHIFT_LEFT));
        assertEquals(Money.ofMinor(320), ShopCommand.times(Money.ofMinor(5), 64));
    }
}
