package com.ourserver.gamecore.common.item;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomItemsTest {

    private static final CustomItemDefinition CONDENSED_IRON =
            new CustomItemDefinition("condensed_iron", Material.IRON_BLOCK, 1);
    private static final CustomItemDefinition TERMINAL_FRAME =
            new CustomItemDefinition("terminal_frame", Material.OBSERVER, 1);

    private static final CustomItemKeys KEYS = new CustomItemKeys(
            new NamespacedKey("gamecore", CustomItemKeys.ITEM_ID),
            new NamespacedKey("gamecore", CustomItemKeys.ITEM_VERSION)
    );

    private static CustomItems create(List<CustomItemProvider> providers) {
        return CustomItems.create(KEYS, providers, material -> material != Material.AIR);
    }

    @Test
    void registersProvidersInOrder() {
        CustomItems items = create(List.of(
                builder -> builder.register(CONDENSED_IRON),
                builder -> builder.register(TERMINAL_FRAME)));

        assertEquals(List.of(CONDENSED_IRON, TERMINAL_FRAME), items.registry().getAll());
    }

    @Test
    void noProvidersGivesEmptyRegistry() {
        assertTrue(create(List.of()).registry().getAll().isEmpty());
    }

    @Test
    void duplicateIdAcrossProvidersFails() {
        CustomItemDefinition otherIron = new CustomItemDefinition("condensed_iron", Material.IRON_INGOT, 1);

        assertThrows(IllegalArgumentException.class, () -> create(List.of(
                builder -> builder.register(CONDENSED_IRON),
                builder -> builder.register(otherIron))));
    }

    @Test
    void registryIsFrozenAfterCreate() {
        List<CustomItemRegistry.Builder> captured = new ArrayList<>();
        CustomItems items = create(List.of(builder -> {
            builder.register(CONDENSED_IRON);
            captured.add(builder);
        }));

        captured.getFirst().register(TERMINAL_FRAME);

        assertEquals(List.of(CONDENSED_IRON), items.registry().getAll());
        assertTrue(items.registry().find("terminal_frame").isEmpty());
    }

    @Test
    void servicesShareTheFrozenRegistryAndKeys() {
        CustomItems items = create(List.of(builder -> builder.register(CONDENSED_IRON)));

        assertSame(KEYS, items.keys());
        assertEquals(new CustomItemIdentification.Valid(CONDENSED_IRON),
                items.identifier().classify(Material.IRON_BLOCK, "condensed_iron", 1));
    }

    @Test
    void rejectsNullArguments() {
        assertThrows(NullPointerException.class, () -> CustomItems.create(null, List.of(), material -> true));
        assertThrows(NullPointerException.class, () -> CustomItems.create(KEYS, null, material -> true));
    }

    @Test
    void recordRejectsNullServices() {
        CustomItems items = create(List.of());

        assertThrows(NullPointerException.class,
                () -> new CustomItems(null, items.registry(), items.identifier(), items.factory()));
        assertThrows(NullPointerException.class,
                () -> new CustomItems(items.keys(), items.registry(), items.identifier(), null));
    }
}
