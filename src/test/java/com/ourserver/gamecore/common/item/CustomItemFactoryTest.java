package com.ourserver.gamecore.common.item;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Covers the checks that run before an ItemStack exists. Creating the stack,
 * applying the appearance and writing PDC need a running server.
 */
class CustomItemFactoryTest {

    private static final CustomItemDefinition CONDENSED_IRON =
            new CustomItemDefinition("condensed_iron", Material.IRON_BLOCK, 1);

    private static final CustomItemKeys KEYS = new CustomItemKeys(
            new NamespacedKey("gamecore", CustomItemKeys.ITEM_ID),
            new NamespacedKey("gamecore", CustomItemKeys.ITEM_VERSION)
    );

    // The real base material check needs a running server.
    private final CustomItemFactory factory = new CustomItemFactory(new CustomItemIdentifier(
            CustomItemRegistry.builder(material -> material != Material.AIR)
                    .register(CONDENSED_IRON)
                    .build(),
            KEYS
    ));

    @Test
    void rejectsNullIdentifier() {
        assertThrows(NullPointerException.class, () -> new CustomItemFactory(null));
    }

    @Test
    void createRejectsNullDefinition() {
        assertThrows(NullPointerException.class, () -> factory.create(null));
    }

    @Test
    void createRejectsUnregisteredDefinition() {
        CustomItemDefinition unregistered =
                new CustomItemDefinition("condensed_gold", Material.GOLD_BLOCK, 1);

        // Fails before touching the ItemStack, so no server is needed.
        assertThrows(IllegalArgumentException.class, () -> factory.create(unregistered));
    }

    @Test
    void createRejectsLookalikeOfRegisteredDefinition() {
        CustomItemDefinition lookalike =
                new CustomItemDefinition("condensed_iron", Material.IRON_INGOT, 1);

        assertThrows(IllegalArgumentException.class, () -> factory.create(lookalike));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, Integer.MIN_VALUE})
    void createRejectsAmountBelowOne(int amount) {
        assertThrows(IllegalArgumentException.class, () -> factory.create(CONDENSED_IRON, amount));
    }
}
