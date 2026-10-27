package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import com.ourserver.gamecore.common.item.CustomItemKeys;
import com.ourserver.gamecore.common.item.TestCustomItems;
import com.ourserver.gamecore.common.item.TestRegistries;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers the guard's decisions. The event handlers themselves read ItemStacks and need a
 * running server; they are checked on a real server (MS-54).
 */
class CompressionItemGuardTest {

    private static final CustomItemKeys KEYS = new CustomItemKeys(
            new NamespacedKey("gamecore", CustomItemKeys.ITEM_ID),
            new NamespacedKey("gamecore", CustomItemKeys.ITEM_VERSION));

    private final CompressionItemGuard guard = new CompressionItemGuard(
            CompressionRegistry.ofEnabled(),
            new CustomItemIdentifier(TestRegistries.builderWithoutMaterialCheck().build(), KEYS));

    private static final CustomItemIdentification VALID_CONDENSED =
            new CustomItemIdentification.Valid(CompressionItems.CONDENSED_BONE_MEAL);

    @Test
    void anyCondensedFindsOneAmongVanillaItems() {
        assertTrue(guard.anyCondensed(Stream.of(
                new CustomItemIdentification.NotCustom(),
                VALID_CONDENSED,
                new CustomItemIdentification.NotCustom())));
    }

    @Test
    void damagedCondensedItemsAreGuardedToo() {
        assertTrue(guard.anyCondensed(Stream.of(
                new CustomItemIdentification.Outdated(CompressionItems.CONDENSED_BONE_MEAL, 0))));
        assertTrue(guard.anyCondensed(Stream.of(
                new CustomItemIdentification.MaterialMismatch(CompressionItems.CONDENSED_BONE_MEAL, Material.STICK))));
    }

    @Test
    void vanillaAndOtherCustomItemsAreNotGuarded() {
        assertFalse(guard.anyCondensed(Stream.of(
                new CustomItemIdentification.NotCustom(),
                new CustomItemIdentification.Malformed("Condensed_Bone_Meal"),
                new CustomItemIdentification.Unregistered("condensed_iron"),
                new CustomItemIdentification.Valid(TestCustomItems.TEST_CUSTOM_ITEM))));
    }

    @Test
    void emptyMatrixHasNothingToGuard() {
        assertFalse(guard.anyCondensed(Stream.empty()));
    }

    @Test
    void dispenserDoesNotFireCondensedItems() {
        assertTrue(CompressionItemGuard.blocksDispense(Material.DISPENSER, true));
    }

    @Test
    void dropperMayMoveCondensedItems() {
        assertFalse(CompressionItemGuard.blocksDispense(Material.DROPPER, true));
    }

    @Test
    void dispenserFiresVanillaItemsAsUsual() {
        assertFalse(CompressionItemGuard.blocksDispense(Material.DISPENSER, false));
    }

    @Test
    void nullDependenciesAreRejected() {
        CustomItemIdentifier identifier =
                new CustomItemIdentifier(TestRegistries.builderWithoutMaterialCheck().build(), KEYS);

        assertThrows(NullPointerException.class, () -> new CompressionItemGuard(null, identifier));
        assertThrows(NullPointerException.class,
                () -> new CompressionItemGuard(CompressionRegistry.ofEnabled(), null));
    }

    @Test
    void moduleRejectsNullDependencies() {
        assertThrows(NullPointerException.class, () -> new CompressionModule(null, null));
    }
}
