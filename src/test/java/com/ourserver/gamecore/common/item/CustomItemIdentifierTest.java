package com.ourserver.gamecore.common.item;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Covers everything after the PDC read. Reading and writing a real ItemStack's
 * PDC needs a running server and is not tested here.
 */
class CustomItemIdentifierTest {

    private static final CustomItemDefinition CONDENSED_IRON =
            new CustomItemDefinition("condensed_iron", Material.IRON_BLOCK, 1);
    private static final CustomItemDefinition TERMINAL_FRAME =
            new CustomItemDefinition("terminal_frame", Material.OBSERVER, 3);

    private static final CustomItemKeys KEYS = new CustomItemKeys(
            new NamespacedKey("gamecore", CustomItemKeys.ITEM_ID),
            new NamespacedKey("gamecore", CustomItemKeys.ITEM_VERSION)
    );

    // The real base material check needs a running server.
    private final CustomItemIdentifier identifier = new CustomItemIdentifier(
            CustomItemRegistry.builder(material -> material != Material.AIR)
                    .register(CONDENSED_IRON)
                    .register(TERMINAL_FRAME)
                    .build(),
            KEYS
    );

    @Test
    void rejectsNullDependencies() {
        CustomItemRegistry registry = CustomItemRegistry.builder(material -> true).build();

        assertThrows(NullPointerException.class, () -> new CustomItemIdentifier(null, KEYS));
        assertThrows(NullPointerException.class, () -> new CustomItemIdentifier(registry, null));
    }

    @Test
    void nullItemIsNotCustom() {
        assertEquals(new CustomItemIdentification.NotCustom(), identifier.identify(null));
    }

    @Test
    void currentVersionIsValid() {
        assertEquals(new CustomItemIdentification.Valid(CONDENSED_IRON),
                identifier.classify(Material.IRON_BLOCK, "condensed_iron", 1));
    }

    @Test
    void olderVersionIsOutdated() {
        assertEquals(new CustomItemIdentification.Outdated(TERMINAL_FRAME, 2),
                identifier.classify(Material.OBSERVER, "terminal_frame", 2));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Condensed_Iron", "gamecore:condensed_iron", "condensed iron", ""})
    void forgedIdIsMalformed(String rawId) {
        assertEquals(new CustomItemIdentification.Malformed(rawId),
                identifier.classify(Material.IRON_BLOCK, rawId, 1));
    }

    @Test
    void nonStringIdIsMalformed() {
        assertEquals(new CustomItemIdentification.Malformed(null),
                identifier.classify(Material.IRON_BLOCK, null, 1));
    }

    @Test
    void wellFormedUnknownIdIsUnregistered() {
        assertEquals(new CustomItemIdentification.Unregistered("condensed_gold"),
                identifier.classify(Material.GOLD_BLOCK, "condensed_gold", 1));
    }

    @Test
    void wrongMaterialIsMaterialMismatch() {
        assertEquals(new CustomItemIdentification.MaterialMismatch(CONDENSED_IRON, Material.IRON_INGOT),
                identifier.classify(Material.IRON_INGOT, "condensed_iron", 1));
    }

    @Test
    void materialIsCheckedBeforeVersion() {
        assertEquals(new CustomItemIdentification.MaterialMismatch(CONDENSED_IRON, Material.STONE),
                identifier.classify(Material.STONE, "condensed_iron", null));
    }

    @Test
    void missingVersionIsInvalid() {
        assertEquals(new CustomItemIdentification.InvalidVersion(CONDENSED_IRON, null),
                identifier.classify(Material.IRON_BLOCK, "condensed_iron", null));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, Integer.MIN_VALUE})
    void versionBelowOneIsInvalid(int storedVersion) {
        assertEquals(new CustomItemIdentification.InvalidVersion(TERMINAL_FRAME, storedVersion),
                identifier.classify(Material.OBSERVER, "terminal_frame", storedVersion));
    }

    @ParameterizedTest
    @ValueSource(ints = {4, Integer.MAX_VALUE})
    void versionNewerThanDefinitionIsInvalid(int storedVersion) {
        assertEquals(new CustomItemIdentification.InvalidVersion(TERMINAL_FRAME, storedVersion),
                identifier.classify(Material.OBSERVER, "terminal_frame", storedVersion));
    }

    @Test
    void classifyRejectsNullMaterial() {
        assertThrows(NullPointerException.class,
                () -> identifier.classify(null, "condensed_iron", 1));
    }
}
