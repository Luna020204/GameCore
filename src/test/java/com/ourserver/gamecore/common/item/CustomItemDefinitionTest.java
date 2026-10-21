package com.ourserver.gamecore.common.item;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomItemDefinitionTest {

    @Test
    void createsValidDefinition() {
        CustomItemDefinition definition =
                new CustomItemDefinition("condensed_iron", Material.IRON_BLOCK, 1);

        assertEquals("condensed_iron", definition.id());
        assertEquals(Material.IRON_BLOCK, definition.baseMaterial());
        assertEquals(1, definition.version());
    }

    @Test
    void rejectsNullId() {
        assertThrows(NullPointerException.class,
                () -> new CustomItemDefinition(null, Material.IRON_BLOCK, 1));
    }

    @Test
    void rejectsNullBaseMaterial() {
        assertThrows(NullPointerException.class,
                () -> new CustomItemDefinition("condensed_iron", null, 1));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "Condensed_iron",
            "condensed iron",
            "gamecore:condensed_iron",
            "condensed-iron",
            "condensed.iron",
            "_condensed_iron",
            "9_condensed_iron",
            "condensed_iron\n"
    })
    void rejectsMalformedId(String id) {
        assertThrows(IllegalArgumentException.class,
                () -> new CustomItemDefinition(id, Material.IRON_BLOCK, 1));
    }

    @Test
    void acceptsIdAtMaximumLength() {
        String id = "a".repeat(64);

        assertEquals(id, new CustomItemDefinition(id, Material.IRON_BLOCK, 1).id());
    }

    @Test
    void rejectsIdOverMaximumLength() {
        String id = "a".repeat(65);

        assertThrows(IllegalArgumentException.class,
                () -> new CustomItemDefinition(id, Material.IRON_BLOCK, 1));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, Integer.MIN_VALUE})
    void rejectsVersionBelowOne(int version) {
        assertThrows(IllegalArgumentException.class,
                () -> new CustomItemDefinition("condensed_iron", Material.IRON_BLOCK, version));
    }

    @Test
    @SuppressWarnings("removal")
    void rejectsLegacyBaseMaterial() {
        assertThrows(IllegalArgumentException.class,
                () -> new CustomItemDefinition("condensed_iron", Material.LEGACY_IRON_BLOCK, 1));
    }

    @Test
    void isValidIdHandlesNull() {
        assertFalse(CustomItemDefinition.isValidId(null));
    }

    @Test
    void isValidIdAcceptsSingleLetter() {
        assertTrue(CustomItemDefinition.isValidId("a"));
    }

    @Test
    void threeArgumentConstructorHasNoAppearance() {
        CustomItemDefinition definition =
                new CustomItemDefinition("condensed_iron", Material.IRON_BLOCK, 1);

        assertEquals(CustomItemAppearance.NONE, definition.appearance());
    }

    @Test
    void keepsGivenAppearance() {
        CustomItemAppearance appearance = CustomItemAppearance.of(Component.text("Condensed Iron"));

        assertEquals(appearance,
                new CustomItemDefinition("condensed_iron", Material.IRON_BLOCK, 1, appearance).appearance());
    }

    @Test
    void rejectsNullAppearance() {
        assertThrows(NullPointerException.class,
                () -> new CustomItemDefinition("condensed_iron", Material.IRON_BLOCK, 1, null));
    }
}
