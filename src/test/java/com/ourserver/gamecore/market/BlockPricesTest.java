package com.ourserver.gamecore.market;

import com.ourserver.gamecore.economy.MarketResource;
import com.ourserver.gamecore.economy.PriceCurve;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every placeable block has a price by rarity; common blocks are cheapest. */
class BlockPricesTest {

    // What a server lists as placeable; Material.isBlock needs a running server, so tests name them.
    static final List<String> PLACEABLE = List.of("STONE", "COBBLESTONE", "COBBLESTONE_STAIRS", "COBBLESTONE_SLAB",
            "DIRT", "SAND", "OAK_LOG", "OAK_PLANKS", "OAK_SLAB", "OAK_STAIRS", "OAK_DOOR", "COAL_ORE", "REDSTONE_ORE",
            "LAPIS_ORE", "DIAMOND_ORE", "DEEPSLATE_DIAMOND_ORE", "ANCIENT_DEBRIS", "DIAMOND_BLOCK", "IRON_BLOCK",
            "IRON_ORE", "DEEPSLATE_IRON_ORE", "RAW_GOLD_BLOCK", "BONE_BLOCK", "COPPER_BLOCK", "COPPER_DOOR",
            "CUT_COPPER", "CUT_COPPER_SLAB", "MOSS_BLOCK", "WHITE_WOOL", "WHITE_CARPET", "GLASS", "BEDROCK", "BARRIER",
            "COMMAND_BLOCK", "SPAWNER", "SHULKER_BOX", "RED_SHULKER_BOX", "END_PORTAL_FRAME", "INFESTED_STONE",
            "POPPY", "CRAFTING_TABLE", "BEACON", "STONE_BRICKS", "STONE_BRICK_STAIRS");
    private static final BlockPrices PRICES = BlockPrices.of(BigDecimal.ONE, PLACEABLE);

    private static BigDecimal base(Material material) {
        BlockPrices.Sale sale = PRICES.sale(material).orElseThrow(() -> new AssertionError(material + " is not bought"));
        return PRICES.curves().get(sale.resource()).basePrice();
    }

    @Test
    void hundredsOfBlocksAreBoughtEachAsItsOwnResource() {
        assertEquals(PLACEABLE.size() - 8, PRICES.size(), "all but the 8 never bought");
        BlockPrices.Sale stone = PRICES.sale(Material.COBBLESTONE).orElseThrow();
        assertEquals(MarketResource.block("cobblestone"), stone.resource());
        assertEquals(1, stone.rawPerItem());
        assertTrue(stone.resource().isBlock());
    }

    @Test
    void commonerOresAreCheaper() {
        assertEquals(0, new BigDecimal("1").compareTo(base(Material.COBBLESTONE)), "0.01 coins = 1 minor");
        assertTrue(base(Material.COBBLESTONE).compareTo(base(Material.COAL_ORE)) < 0);
        assertTrue(base(Material.COAL_ORE).compareTo(base(Material.REDSTONE_ORE)) < 0);
        assertTrue(base(Material.REDSTONE_ORE).compareTo(base(Material.LAPIS_ORE)) < 0);
        assertTrue(base(Material.LAPIS_ORE).compareTo(base(Material.DIAMOND_ORE)) < 0);
        assertTrue(base(Material.DIAMOND_ORE).compareTo(base(Material.ANCIENT_DEBRIS)) < 0);
        assertEquals(0, new BigDecimal("1500").compareTo(base(Material.DIAMOND_ORE)), "15 coins");
    }

    @Test
    void coreResourcesInBlockFormSellAsThatResource() {
        assertEquals(new BlockPrices.Sale(MarketResource.IRON, 9), PRICES.sale(Material.IRON_BLOCK).orElseThrow());
        assertEquals(new BlockPrices.Sale(MarketResource.IRON, 1), PRICES.sale(Material.DEEPSLATE_IRON_ORE).orElseThrow());
        assertEquals(new BlockPrices.Sale(MarketResource.GOLD, 9), PRICES.sale(Material.RAW_GOLD_BLOCK).orElseThrow());
        assertEquals(new BlockPrices.Sale(MarketResource.BONE_MEAL, 9), PRICES.sale(Material.BONE_BLOCK).orElseThrow());
        assertFalse(PRICES.curves().containsKey(MarketResource.IRON), "core curves come from config.yml");
    }

    @Test
    void unobtainableBlocksAndContainersOfItemsAreNotBought() {
        for (Material material : new Material[]{Material.BEDROCK, Material.BARRIER, Material.COMMAND_BLOCK,
                Material.SPAWNER, Material.SHULKER_BOX, Material.RED_SHULKER_BOX, Material.END_PORTAL_FRAME,
                Material.INFESTED_STONE, Material.DIAMOND, Material.STICK}) {
            assertTrue(PRICES.sale(material).isEmpty(), material.name());
        }
    }

    @Test
    void namesTooLongForTheSalesTableAreNotBought() {
        BlockPrices prices = BlockPrices.of(BigDecimal.ONE, List.of("WAXED_WEATHERED_CUT_COPPER_STAIRS",
                "POLISHED_BLACKSTONE_PRESSURE_PLATE", "WAXED_OXIDIZED_CUT_COPPER_STAIRS"));
        assertTrue(prices.sale(Material.WAXED_WEATHERED_CUT_COPPER_STAIRS).isEmpty(), "33 characters");
        assertTrue(prices.sale(Material.POLISHED_BLACKSTONE_PRESSURE_PLATE).isEmpty(), "34 characters");
        assertTrue(prices.sale(Material.WAXED_OXIDIZED_CUT_COPPER_STAIRS).isPresent(), "32 characters fit");
        assertThrows(IllegalArgumentException.class, () -> MarketResource.block("a".repeat(33)));
    }

    @Test
    void shapesAreWorthNoMoreThanTheBlocksTheyAreCutFrom() {
        assertEquals(0, base(Material.OAK_LOG).compareTo(base(Material.OAK_PLANKS).multiply(BigDecimal.valueOf(4))),
                "one log makes four planks");
        assertEquals(0, base(Material.OAK_SLAB).multiply(BigDecimal.TWO).compareTo(base(Material.OAK_PLANKS)));
        assertEquals(0, base(Material.COBBLESTONE_STAIRS).compareTo(base(Material.COBBLESTONE)));
        assertTrue(base(Material.COPPER_DOOR).compareTo(base(Material.COPPER_BLOCK)) < 0, "a door takes fewer ingots");
        assertTrue(base(Material.MOSS_BLOCK).compareTo(base(Material.COBBLESTONE)) < 0, "bone meal spreads moss");
    }

    @Test
    void everyCurveIsValidAndCheapBlocksFallSlowly() {
        for (Map.Entry<MarketResource, PriceCurve> entry : PRICES.curves().entrySet()) {
            PriceCurve curve = entry.getValue();
            assertTrue(curve.basePrice().signum() > 0, entry.getKey().code());
            assertTrue(curve.basePrice().scale() <= 6, entry.getKey().code());
            assertTrue(curve.threshold() >= 20 && curve.threshold() <= 20_000, entry.getKey().code());
            assertEquals(0, curve.ceilingPrice().compareTo(curve.basePrice().multiply(BigDecimal.TWO)));
        }
        assertEquals(20_000, PRICES.curves().get(MarketResource.block("cobblestone")).threshold());
        assertEquals(133, PRICES.curves().get(MarketResource.block("diamond_ore")).threshold());
    }

    @Test
    void configCanSwitchBlocksOffOrScaleThem() {
        assertEquals(0, BlockPrices.from(Map.<String, Object>of(BlockPrices.ENABLED_KEY, false)::get, () -> PLACEABLE).size());
        BlockPrices doubled = BlockPrices.from(Map.<String, Object>of(BlockPrices.MULTIPLIER_KEY, 2)::get, () -> PLACEABLE);
        assertEquals(0, new BigDecimal("3000").compareTo(
                doubled.curves().get(MarketResource.block("diamond_ore")).basePrice()));
        assertThrows(IllegalArgumentException.class,
                () -> BlockPrices.from(Map.<String, Object>of(BlockPrices.MULTIPLIER_KEY, "lots")::get, () -> PLACEABLE));
        assertThrows(IllegalArgumentException.class,
                () -> BlockPrices.from(Map.<String, Object>of(BlockPrices.MULTIPLIER_KEY, 0)::get, () -> PLACEABLE));
    }
}
