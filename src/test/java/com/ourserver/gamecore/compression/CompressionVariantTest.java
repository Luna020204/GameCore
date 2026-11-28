package com.ourserver.gamecore.compression;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompressionVariantTest {

    private static final CompressionVariant BONE_MEAL_T1 =
            new CompressionVariant(CompressionResource.BONE_MEAL, CompressionTier.TIER_1);

    @Test
    void onlyCondensedBoneMealIsEnabled() {
        assertEquals(List.of(BONE_MEAL_T1, new CompressionVariant(CompressionResource.IRON, CompressionTier.TIER_1),
                new CompressionVariant(CompressionResource.GOLD, CompressionTier.TIER_1),
                new CompressionVariant(CompressionResource.DIAMOND, CompressionTier.TIER_1)), CompressionVariant.ENABLED);
    }

    @Test
    void enabledVariantsUseEnabledTiers() {
        CompressionVariant.ENABLED.forEach(variant ->
                assertTrue(variant.tier().isEnabled(), variant.toString()));
    }

    @Test
    void condensedBoneMealIsEnabled() {
        assertTrue(BONE_MEAL_T1.isEnabled());
    }

    @Test
    void emeraldTierOneExistsButIsNotEnabled() {
        CompressionVariant emerald = new CompressionVariant(CompressionResource.EMERALD, CompressionTier.TIER_1);

        assertFalse(emerald.isEnabled());
        assertTrue(new CompressionVariant(CompressionResource.IRON, CompressionTier.TIER_1).isEnabled());
    }

    @Test
    void variantsAboveTierOneAreNotEnabled() {
        assertFalse(new CompressionVariant(CompressionResource.IRON, CompressionTier.TIER_2).isEnabled());
        assertFalse(new CompressionVariant(CompressionResource.IRON, CompressionTier.TIER_3).isEnabled());
    }

    @Test
    void tierAboveTheResourceMaxIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new CompressionVariant(CompressionResource.BONE_MEAL, CompressionTier.TIER_2));
        assertThrows(IllegalArgumentException.class,
                () -> new CompressionVariant(CompressionResource.COPPER, CompressionTier.TIER_3));
    }

    @Test
    void nullsAreRejected() {
        assertThrows(NullPointerException.class, () -> new CompressionVariant(null, CompressionTier.TIER_1));
        assertThrows(NullPointerException.class, () -> new CompressionVariant(CompressionResource.IRON, null));
    }
}
