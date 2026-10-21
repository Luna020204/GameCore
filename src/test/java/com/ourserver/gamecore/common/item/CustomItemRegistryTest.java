package com.ourserver.gamecore.common.item;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomItemRegistryTest {

    private static final CustomItemDefinition CONDENSED_IRON =
            new CustomItemDefinition("condensed_iron", Material.IRON_BLOCK, 1);
    private static final CustomItemDefinition CONDENSED_GOLD =
            new CustomItemDefinition("condensed_gold", Material.GOLD_BLOCK, 1);
    private static final CustomItemDefinition CONDENSED_BONE_MEAL =
            new CustomItemDefinition("condensed_bone_meal", Material.BONE_BLOCK, 2);

    // The real check calls Material.isAir() and isItem(), which need a running server.
    private static CustomItemRegistry.Builder builder() {
        return CustomItemRegistry.builder(material -> material != Material.AIR);
    }

    @Test
    void findsRegisteredDefinition() {
        CustomItemRegistry registry = builder().register(CONDENSED_IRON).build();

        assertEquals(Optional.of(CONDENSED_IRON), registry.find("condensed_iron"));
    }

    @Test
    void findReturnsEmptyForUnregisteredId() {
        CustomItemRegistry registry = builder().register(CONDENSED_IRON).build();

        assertTrue(registry.find("condensed_gold").isEmpty());
    }

    @Test
    void findRejectsNullId() {
        CustomItemRegistry registry = builder().build();

        assertThrows(NullPointerException.class, () -> registry.find(null));
    }

    @Test
    void registerRejectsNullDefinition() {
        assertThrows(NullPointerException.class, () -> builder().register(null));
    }

    @Test
    void rejectsDuplicateIdAndKeepsExistingDefinition() {
        CustomItemDefinition duplicate =
                new CustomItemDefinition("condensed_iron", Material.IRON_INGOT, 3);
        CustomItemRegistry.Builder builder = builder().register(CONDENSED_IRON);

        assertThrows(IllegalArgumentException.class, () -> builder.register(duplicate));

        CustomItemRegistry registry = builder.build();
        assertSame(CONDENSED_IRON, registry.find("condensed_iron").orElseThrow());
        assertEquals(List.of(CONDENSED_IRON), registry.getAll());
    }

    @Test
    void rejectsBaseMaterialThatFailsCheck() {
        CustomItemDefinition airItem = new CustomItemDefinition("air_item", Material.AIR, 1);

        assertThrows(IllegalArgumentException.class, () -> builder().register(airItem));
    }

    @Test
    void lookupReturnsValidForRegisteredId() {
        CustomItemRegistry registry = builder().register(CONDENSED_IRON).build();

        CustomItemLookup.Valid valid = assertInstanceOf(
                CustomItemLookup.Valid.class, registry.lookup("condensed_iron"));
        assertSame(CONDENSED_IRON, valid.definition());
    }

    @Test
    void lookupReturnsUnregisteredForWellFormedUnknownId() {
        CustomItemRegistry registry = builder().register(CONDENSED_IRON).build();

        assertEquals(new CustomItemLookup.Unregistered("condensed_gold"),
                registry.lookup("condensed_gold"));
    }

    @Test
    void lookupReturnsMalformedForForgedId() {
        CustomItemRegistry registry = builder().register(CONDENSED_IRON).build();

        assertEquals(new CustomItemLookup.Malformed("Condensed_Iron"),
                registry.lookup("Condensed_Iron"));
        assertEquals(new CustomItemLookup.Malformed("gamecore:condensed_iron"),
                registry.lookup("gamecore:condensed_iron"));
        assertEquals(new CustomItemLookup.Malformed(""), registry.lookup(""));
    }

    @Test
    void lookupReturnsMalformedForNullId() {
        CustomItemRegistry registry = builder().build();

        assertEquals(new CustomItemLookup.Malformed(null), registry.lookup(null));
    }

    @Test
    void getAllKeepsRegistrationOrder() {
        CustomItemRegistry registry = builder()
                .register(CONDENSED_IRON)
                .register(CONDENSED_GOLD)
                .register(CONDENSED_BONE_MEAL)
                .build();

        assertEquals(List.of(CONDENSED_IRON, CONDENSED_GOLD, CONDENSED_BONE_MEAL),
                registry.getAll());
    }

    @Test
    void getAllIsUnmodifiable() {
        CustomItemRegistry registry = builder().register(CONDENSED_IRON).build();

        assertThrows(UnsupportedOperationException.class,
                () -> registry.getAll().add(CONDENSED_GOLD));
    }

    @Test
    void builtRegistryIsNotAffectedByLaterRegistrations() {
        CustomItemRegistry.Builder builder = builder().register(CONDENSED_IRON);
        CustomItemRegistry registry = builder.build();

        builder.register(CONDENSED_GOLD);

        assertTrue(registry.find("condensed_gold").isEmpty());
        assertEquals(List.of(CONDENSED_IRON), registry.getAll());
    }
}
