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

/** The server shop's fixed prices can never be bought low and sold back high, even by crafting. */
class ShopPricesTest {

    private static final ShopPrices SHOP = ShopPrices.of(BigDecimal.valueOf(5));

    @Test
    void everyItemIsARealItem() {
        for (ShopPrices.Category category : ShopPrices.Category.values()) {
            assertNotNull(Material.getMaterial(category.icon()), category.icon());
            for (String name : SHOP.prices(category).keySet()) {
                assertNotNull(Material.getMaterial(name), name);
            }
        }
    }

    @Test
    void theBuildingShopHasEveryWoolAndConcreteColour() {
        Map<String, Money> building = SHOP.prices(ShopPrices.Category.BUILDING);
        for (String colour : ShopPrices.COLOURS) {
            assertEquals(Money.ofMinor(20), building.get(colour + "_WOOL"), colour);
            assertEquals(Money.ofMinor(8), building.get(colour + "_CONCRETE"), colour);
        }
        assertEquals(16, ShopPrices.COLOURS.size());
        assertEquals(ShopPrices.BUILDING.size() + 32, building.size());
    }

    @Test
    void buyingCostsMoreThanTheServerEverPaysBack() {
        for (ShopPrices.Category category : ShopPrices.Category.values()) {
            for (Map.Entry<String, Money> entry : SHOP.prices(category).entrySet()) {
                BigDecimal mostPaidMinor = BlockPrices.priceInCoins(entry.getKey())
                        .map(coins -> coins.multiply(BigDecimal.valueOf(200))).orElse(BigDecimal.ZERO);
                assertTrue(BigDecimal.valueOf(entry.getValue().minor()).compareTo(mostPaidMinor) > 0, entry.getKey());
            }
        }
    }

    @Test
    void nineRedstoneDustCostMoreThanTheBlockTheyCraftSellsFor() {
        long dust = SHOP.prices(ShopPrices.Category.FACTORY).get("REDSTONE").minor();
        BigDecimal blockMostPaidMinor = BlockPrices.priceInCoins("REDSTONE_BLOCK").orElseThrow().multiply(BigDecimal.valueOf(200));
        assertTrue(BigDecimal.valueOf(dust * 9).compareTo(blockMostPaidMinor) > 0);
    }

    @Test
    void factoryBlocksCostMoreThanBuildingBlocks() {
        assertEquals(Money.ofMinor(5), SHOP.prices(ShopPrices.Category.BUILDING).get("COBBLESTONE"));
        assertEquals(Money.ofMinor(1500), SHOP.prices(ShopPrices.Category.FACTORY).get("HOPPER"));
        assertEquals(Money.ofMinor(1000), SHOP.price("OBSERVER"));
        assertTrue(SHOP.prices(ShopPrices.Category.FACTORY).values().stream().allMatch(price -> price.minor() >= 30));
    }

    @Test
    void aMultiplierThatWouldLetPlayersResellIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> ShopPrices.of(BigDecimal.valueOf(2)));
        assertTrue(ShopPrices.from(Map.<String, Object>of(ShopPrices.ENABLED_KEY, false)::get).isEmpty());
    }

    @Test
    void clicksBuyOneSixteenOrAStack() {
        assertEquals(1, ShopCommand.amount(ClickType.LEFT));
        assertEquals(16, ShopCommand.amount(ClickType.RIGHT));
        assertEquals(64, ShopCommand.amount(ClickType.SHIFT_LEFT));
        assertEquals(Money.ofMinor(320), ShopCommand.times(Money.ofMinor(5), 64));
    }
}
