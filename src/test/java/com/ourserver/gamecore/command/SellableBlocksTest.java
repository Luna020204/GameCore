package com.ourserver.gamecore.command;

import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.compression.CompressionRegistry;
import com.ourserver.gamecore.economy.MarketResource;
import com.ourserver.gamecore.market.BlockPrices;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Blocks sell as their own resource, marked as blocks so /sell inventory leaves them alone. */
class SellableBlocksTest {

    private static final SellableItems ITEMS = new SellableItems(CompressionRegistry.ofEnabled(),
            BlockPrices.of(BigDecimal.ONE, List.of("COBBLESTONE", "IRON_BLOCK", "BEDROCK")));
    private static final CustomItemIdentification NOT_CUSTOM = new CustomItemIdentification.NotCustom();

    @Test
    void aBlockIsItsOwnResourceAndMarkedAsABlock() {
        SellableItems.Sellable cobble = ITEMS.classify(Material.COBBLESTONE, 64, NOT_CUSTOM).orElseThrow();
        assertEquals(new SellableItems.Sellable(MarketResource.block("cobblestone"), 64, true), cobble);
    }

    @Test
    void anIronBlockIsNineIronButStillABlock() {
        assertEquals(new SellableItems.Sellable(MarketResource.IRON, 18, true),
                ITEMS.classify(Material.IRON_BLOCK, 2, NOT_CUSTOM).orElseThrow());
    }

    @Test
    void ingotsAreNotBlocksAndBedrockIsNotBought() {
        assertEquals(new SellableItems.Sellable(MarketResource.IRON, 5, false),
                ITEMS.classify(Material.IRON_INGOT, 5, NOT_CUSTOM).orElseThrow());
        assertTrue(ITEMS.classify(Material.BEDROCK, 1, NOT_CUSTOM).isEmpty());
    }
}
