package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemDefinition;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.TestCustomItems;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompressionRegistryTest {

    private static final CompressionVariant BONE_MEAL_T1 =
            new CompressionVariant(CompressionResource.BONE_MEAL, CompressionTier.TIER_1);
    private static final CustomItemDefinition CONDENSED_BONE_MEAL = CompressionItems.CONDENSED_BONE_MEAL;

    private final CompressionRegistry registry = CompressionRegistry.ofEnabled();

    @Test
    void findsCondensedBoneMealById() {
        assertEquals(Optional.of(BONE_MEAL_T1), registry.findById("condensed_bone_meal"));
    }

    @Test
    void unknownIdIsEmpty() {
        assertTrue(registry.findById("condensed_emerald").isEmpty());
        assertTrue(registry.findById("test_custom_item").isEmpty());
    }

    @Test
    void enabledRegistryKnowsTheEnabledCondensedItems() {
        assertEquals(List.of("condensed_bone_meal", "condensed_iron", "condensed_gold", "condensed_diamond"), registry.ids());
    }

    @Test
    void validCondensedItemGivesItsVariant() {
        assertEquals(Optional.of(BONE_MEAL_T1),
                registry.variantOf(new CustomItemIdentification.Valid(CONDENSED_BONE_MEAL)));
    }

    @Test
    void variantGivesResourceAndTier() {
        CompressionVariant variant = registry.variantOf(new CustomItemIdentification.Valid(CONDENSED_BONE_MEAL))
                .orElseThrow();

        assertEquals(CompressionResource.BONE_MEAL, variant.resource());
        assertEquals(CompressionTier.TIER_1, variant.tier());
    }

    @Test
    void damagedCondensedItemsStillCountAsCondensed() {
        List<CustomItemIdentification> damaged = List.of(
                new CustomItemIdentification.Outdated(CONDENSED_BONE_MEAL, 0),
                new CustomItemIdentification.InvalidVersion(CONDENSED_BONE_MEAL, null),
                new CustomItemIdentification.InvalidVersion(CONDENSED_BONE_MEAL, 2),
                new CustomItemIdentification.MaterialMismatch(CONDENSED_BONE_MEAL, Material.STICK));

        for (CustomItemIdentification identification : damaged) {
            assertEquals(Optional.of(BONE_MEAL_T1), registry.variantOf(identification), identification.toString());
            assertTrue(registry.isCondensedItem(identification), identification.toString());
        }
    }

    @Test
    void itemsWithoutACondensedDefinitionAreNotCondensed() {
        List<CustomItemIdentification> others = List.of(
                new CustomItemIdentification.NotCustom(),
                new CustomItemIdentification.Malformed("Condensed_Bone_Meal"),
                new CustomItemIdentification.Malformed(null),
                new CustomItemIdentification.Unregistered("condensed_iron"),
                new CustomItemIdentification.Valid(TestCustomItems.TEST_CUSTOM_ITEM));

        for (CustomItemIdentification identification : others) {
            assertTrue(registry.variantOf(identification).isEmpty(), identification.toString());
            assertFalse(registry.isCondensedItem(identification), identification.toString());
        }
    }

    @Test
    void lookupUsesTheIdNotTheDefinitionObject() {
        // Same ID, different object: still the condensed variant, because items are found by ID.
        CustomItemDefinition sameId = new CustomItemDefinition("condensed_bone_meal", Material.BONE_MEAL, 1);

        assertEquals(Optional.of(BONE_MEAL_T1), registry.variantOf(new CustomItemIdentification.Valid(sameId)));
    }

    @Test
    void duplicateIdsAreRejected() {
        Map<CompressionVariant, CustomItemDefinition> clash = new LinkedHashMap<>();
        clash.put(BONE_MEAL_T1, CONDENSED_BONE_MEAL);
        clash.put(new CompressionVariant(CompressionResource.IRON, CompressionTier.TIER_1), CONDENSED_BONE_MEAL);

        assertThrows(IllegalArgumentException.class, () -> new CompressionRegistry(clash));
    }

    @Test
    void idsKeepTheGivenOrderAndCannotBeChanged() {
        Map<CompressionVariant, CustomItemDefinition> two = new LinkedHashMap<>();
        CompressionVariant iron = new CompressionVariant(CompressionResource.IRON, CompressionTier.TIER_1);
        two.put(iron, new CustomItemDefinition("condensed_iron", Material.IRON_INGOT, 1));
        two.put(BONE_MEAL_T1, CONDENSED_BONE_MEAL);
        CompressionRegistry custom = new CompressionRegistry(two);

        assertEquals(List.of("condensed_iron", "condensed_bone_meal"), custom.ids());
        assertEquals(Optional.of(iron), custom.findById("condensed_iron"));
        assertThrows(UnsupportedOperationException.class, () -> custom.ids().add("x"));
    }

    @Test
    void laterChangesToTheSourceMapDoNotLeakIn() {
        Map<CompressionVariant, CustomItemDefinition> source = new LinkedHashMap<>();
        source.put(BONE_MEAL_T1, CONDENSED_BONE_MEAL);
        CompressionRegistry copy = new CompressionRegistry(source);

        source.put(new CompressionVariant(CompressionResource.IRON, CompressionTier.TIER_1),
                new CustomItemDefinition("condensed_iron", Material.IRON_INGOT, 1));

        assertTrue(copy.findById("condensed_iron").isEmpty());
    }

    @Test
    void emptyRegistryKnowsNothing() {
        CompressionRegistry empty = new CompressionRegistry(Map.of());

        assertTrue(empty.ids().isEmpty());
        assertFalse(empty.isCondensedItem(new CustomItemIdentification.Valid(CONDENSED_BONE_MEAL)));
    }

    @Test
    void nullsAreRejected() {
        assertThrows(NullPointerException.class, () -> new CompressionRegistry(null));
        assertThrows(NullPointerException.class, () -> registry.findById(null));
        assertThrows(NullPointerException.class, () -> registry.variantOf(null));
    }
}
