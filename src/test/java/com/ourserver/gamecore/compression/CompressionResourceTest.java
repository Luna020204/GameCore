package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemDefinition;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompressionResourceTest {

    @Test
    void thereAreTwelveResources() {
        assertEquals(12, CompressionResource.values().length);
    }

    @Test
    void maxTiersMatchTheGdd() {
        Map<CompressionTier, Set<CompressionResource>> byMaxTier = Arrays.stream(CompressionResource.values())
                .collect(Collectors.groupingBy(CompressionResource::maxTier, Collectors.toSet()));

        assertEquals(EnumSet.of(CompressionResource.IRON, CompressionResource.GOLD, CompressionResource.EMERALD),
                byMaxTier.get(CompressionTier.TIER_3));
        assertEquals(EnumSet.of(CompressionResource.SLIME_BALL, CompressionResource.REDSTONE,
                CompressionResource.COPPER), byMaxTier.get(CompressionTier.TIER_2));
        assertEquals(EnumSet.of(CompressionResource.BONE_MEAL, CompressionResource.KELP, CompressionResource.BAMBOO,
                CompressionResource.CACTUS, CompressionResource.COBBLESTONE, CompressionResource.DIAMOND),
                byMaxTier.get(CompressionTier.TIER_1));
    }

    @Test
    void boneMealIsMadeFromVanillaBoneMeal() {
        assertEquals(Material.BONE_MEAL, CompressionResource.BONE_MEAL.rawMaterial());
    }

    @Test
    void rawMaterialsAreAllDifferent() {
        long distinct = Arrays.stream(CompressionResource.values())
                .map(CompressionResource::rawMaterial)
                .distinct()
                .count();

        assertEquals(CompressionResource.values().length, distinct);
    }

    @Test
    void supportsEveryTierUpToItsMaxOnly() {
        assertTrue(CompressionResource.IRON.supports(CompressionTier.TIER_3));
        assertTrue(CompressionResource.COPPER.supports(CompressionTier.TIER_2));
        assertFalse(CompressionResource.COPPER.supports(CompressionTier.TIER_3));
        assertTrue(CompressionResource.BONE_MEAL.supports(CompressionTier.TIER_1));
        assertFalse(CompressionResource.BONE_MEAL.supports(CompressionTier.TIER_2));
    }

    @Test
    void boneMealIdName() {
        assertEquals("bone_meal", CompressionResource.BONE_MEAL.idName());
    }

    @ParameterizedTest
    @EnumSource(CompressionResource.class)
    void everyResourceGivesAValidCondensedItemId(CompressionResource resource) {
        assertTrue(CustomItemDefinition.isValidId("condensed_" + resource.idName()), resource.idName());
    }
}
