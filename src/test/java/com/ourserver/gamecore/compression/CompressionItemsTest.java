package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemDefinition;
import com.ourserver.gamecore.common.item.CustomItemRegistry;
import com.ourserver.gamecore.common.item.TestCustomItems;
import com.ourserver.gamecore.common.item.TestRegistries;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompressionItemsTest {

    private static final CompressionVariant BONE_MEAL_T1 =
            new CompressionVariant(CompressionResource.BONE_MEAL, CompressionTier.TIER_1);

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @Test
    void condensedBoneMealIdMaterialAndVersion() {
        CustomItemDefinition definition = CompressionItems.CONDENSED_BONE_MEAL;

        assertEquals("condensed_bone_meal", definition.id());
        assertEquals(Material.BONE_MEAL, definition.baseMaterial());
        assertEquals(1, definition.version());
    }

    @Test
    void baseMaterialIsTheResourceRawMaterial() {
        CompressionItems.definitions().forEach((variant, definition) ->
                assertEquals(variant.resource().rawMaterial(), definition.baseMaterial(), definition.id()));
    }

    @Test
    void condensedBoneMealHasNameLoreAndGlint() {
        var appearance = CompressionItems.CONDENSED_BONE_MEAL.appearance();

        assertEquals("Condensed Bone Meal", PLAIN.serialize(appearance.name()));
        assertEquals(List.of("원본 본밀 576개"), appearance.lore().stream().map(PLAIN::serialize).toList());
        assertTrue(appearance.enchantGlint());
    }

    @Test
    void nameAndLoreAreNotItalic() {
        var appearance = CompressionItems.CONDENSED_BONE_MEAL.appearance();

        assertEquals(TextDecoration.State.FALSE, appearance.name().decoration(TextDecoration.ITALIC));
        appearance.lore().forEach(line ->
                assertEquals(TextDecoration.State.FALSE, line.decoration(TextDecoration.ITALIC)));
    }

    @Test
    void tierOneIdIsCondensedPlusResource() {
        assertEquals("condensed_bone_meal", CompressionItems.idFor(BONE_MEAL_T1));
        assertEquals("condensed_iron",
                CompressionItems.idFor(new CompressionVariant(CompressionResource.IRON, CompressionTier.TIER_1)));
    }

    @Test
    void higherTierIdsAreNotDecidedYet() {
        assertThrows(IllegalArgumentException.class,
                () -> CompressionItems.idFor(new CompressionVariant(CompressionResource.IRON, CompressionTier.TIER_2)));
    }

    @Test
    void thereIsOneDefinitionPerEnabledVariantInOrder() {
        assertEquals(CompressionVariant.ENABLED, List.copyOf(CompressionItems.definitions().keySet()));
        assertEquals(CompressionItems.CONDENSED_BONE_MEAL, CompressionItems.definitions().get(BONE_MEAL_T1));
    }

    @Test
    void definitionsCannotBeChanged() {
        assertThrows(UnsupportedOperationException.class,
                () -> CompressionItems.definitions().clear());
    }

    @Test
    void registerItemsRegistersOnlyEnabledItems() {
        CustomItemRegistry.Builder builder = TestRegistries.builderWithoutMaterialCheck();
        CompressionItems.registerItems(builder);

        CustomItemRegistry registry = builder.build();
        assertEquals(List.of(CompressionItems.CONDENSED_BONE_MEAL, CompressionItems.CONDENSED_IRON,
                CompressionItems.CONDENSED_GOLD, CompressionItems.CONDENSED_DIAMOND), registry.getAll());
        assertTrue(registry.find("condensed_emerald").isEmpty());
    }

    @Test
    void compressionAndTestItemsCanBeRegisteredTogether() {
        CustomItemRegistry.Builder builder = TestRegistries.builderWithoutMaterialCheck();
        CompressionItems.registerItems(builder);
        TestCustomItems.registerAll(builder);

        assertEquals(5, builder.build().getAll().size());
    }

    @Test
    void registerItemsRejectsNull() {
        assertThrows(NullPointerException.class, () -> CompressionItems.registerItems(null));
    }

    @Test
    void idForRejectsNull() {
        assertThrows(NullPointerException.class, () -> CompressionItems.idFor(null));
    }

    @Test
    void condensedIdIsNotATestItemId() {
        assertFalse(CompressionItems.CONDENSED_BONE_MEAL.id().startsWith(TestCustomItems.ID_PREFIX));
    }
}
