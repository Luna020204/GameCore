package com.ourserver.gamecore.command;

import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.TestCustomItems;
import com.ourserver.gamecore.compression.CompressionItems;
import com.ourserver.gamecore.compression.CompressionRegistry;
import com.ourserver.gamecore.economy.MarketResource;
import com.ourserver.gamecore.economy.SaleRejection;
import com.ourserver.gamecore.economy.SaleResult;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GC-204: which stacks /sell takes and how many raw items they are. */
class SellableItemsTest {

    private static final CustomItemIdentification VANILLA = new CustomItemIdentification.NotCustom();
    private final SellableItems sellable = new SellableItems(CompressionRegistry.ofEnabled());

    @Test
    void vanillaRawItemsAreOneEach() {
        assertEquals(sellable(MarketResource.IRON, 64), sellable.classify(Material.IRON_INGOT, 64, VANILLA));
        assertEquals(sellable(MarketResource.GOLD, 3), sellable.classify(Material.GOLD_INGOT, 3, VANILLA));
        assertEquals(sellable(MarketResource.BONE_MEAL, 1), sellable.classify(Material.BONE_MEAL, 1, VANILLA));
    }

    @Test
    void aValidCondensedItemIs576RawItemsEach() {
        CustomItemIdentification condensed = new CustomItemIdentification.Valid(CompressionItems.CONDENSED_BONE_MEAL);

        assertEquals(sellable(MarketResource.BONE_MEAL, 576), sellable.classify(Material.BONE_MEAL, 1, condensed));
        assertEquals(sellable(MarketResource.BONE_MEAL, 576L * 64), sellable.classify(Material.BONE_MEAL, 64, condensed));
    }

    @Test
    void damagedCondensedAndOtherCustomItemsAreNotBought() {
        assertFalse(sellable.classify(Material.BONE_MEAL, 1,
                new CustomItemIdentification.Outdated(CompressionItems.CONDENSED_BONE_MEAL, 0)).isPresent());
        assertFalse(sellable.classify(Material.BONE_MEAL, 1,
                new CustomItemIdentification.MaterialMismatch(CompressionItems.CONDENSED_BONE_MEAL, Material.STICK)).isPresent());
        assertFalse(sellable.classify(Material.IRON_INGOT, 1,
                new CustomItemIdentification.Unregistered("condensed_iron")).isPresent());
        assertFalse(sellable.classify(Material.STICK, 1,
                new CustomItemIdentification.Valid(TestCustomItems.TEST_CUSTOM_ITEM)).isPresent());
    }

    @Test
    void otherItemsAndEmptyStacksAreNotBought() {
        assertFalse(sellable.classify(Material.DIAMOND, 64, VANILLA).isPresent());
        assertFalse(sellable.classify(Material.IRON_BLOCK, 1, VANILLA).isPresent(), "blocks are not raw items");
        assertFalse(sellable.classify(Material.IRON_INGOT, 0, VANILLA).isPresent());
    }

    @Test
    void everyRefusalHasAPlayerMessage() {
        for (SaleRejection reason : SaleRejection.values()) {
            assertTrue(!SellCommand.explain(new SaleResult.Rejected(reason, "x")).isBlank(), reason.name());
        }
        assertEquals("market.sell", SellCommand.REASON.code());
    }

    @Test
    void saleMessagesSayWhatWasSold() {
        assertEquals(java.util.List.of("640 iron: 1919.30 coins", "576 bone meal: 23.02 coins"),
                SellCommand.soldLines(
                        java.util.Map.of(MarketResource.IRON, 640L, MarketResource.BONE_MEAL, 576L),
                        java.util.Map.of(MarketResource.BONE_MEAL, com.ourserver.gamecore.economy.Money.ofMinor(2302),
                                MarketResource.IRON, com.ourserver.gamecore.economy.Money.ofMinor(191930))));
        assertEquals("bone meal", SellCommand.displayName(MarketResource.BONE_MEAL));
    }

    private static Optional<SellableItems.Sellable> sellable(MarketResource resource, long raw) {
        return Optional.of(new SellableItems.Sellable(resource, raw));
    }
}
