package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemFactory;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import com.ourserver.gamecore.common.item.CustomItemKeys;
import com.ourserver.gamecore.common.item.TestCustomItems;
import com.ourserver.gamecore.common.item.TestRegistries;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers the listener's decisions. The event handlers read ItemStacks and need a running
 * server; they are checked on a real server (MS-60).
 */
class CompressionCraftListenerTest {

    private static final CustomItemKeys KEYS = new CustomItemKeys(
            new NamespacedKey("gamecore", CustomItemKeys.ITEM_ID),
            new NamespacedKey("gamecore", CustomItemKeys.ITEM_VERSION));

    private static final CustomItemIdentifier IDENTIFIER =
            new CustomItemIdentifier(TestRegistries.builderWithoutMaterialCheck().build(), KEYS);

    private final CompressionCraftListener listener = new CompressionCraftListener(
            CondensedRecipe.CONDENSED_BONE_MEAL, IDENTIFIER, new CustomItemFactory(IDENTIFIER));

    @Test
    void vanillaBoneMealIsARawSlot() {
        MatrixSlot slot = CompressionCraftListener.slotOf(
                Material.BONE_MEAL, 64, new CustomItemIdentification.NotCustom());

        assertFalse(slot.custom());
        assertTrue(CondensedRecipe.CONDENSED_BONE_MEAL.match(Collections.nCopies(9, slot)).matched());
    }

    @Test
    void anyCustomIdentificationMakesTheSlotCustom() {
        CustomItemIdentification[] custom = {
                new CustomItemIdentification.Valid(CompressionItems.CONDENSED_BONE_MEAL),
                new CustomItemIdentification.Outdated(CompressionItems.CONDENSED_BONE_MEAL, 0),
                new CustomItemIdentification.InvalidVersion(CompressionItems.CONDENSED_BONE_MEAL, null),
                new CustomItemIdentification.MaterialMismatch(CompressionItems.CONDENSED_BONE_MEAL, Material.BONE_MEAL),
                new CustomItemIdentification.Malformed("Condensed_Bone_Meal"),
                new CustomItemIdentification.Unregistered("condensed_iron"),
                new CustomItemIdentification.Valid(TestCustomItems.TEST_CUSTOM_ITEM),
        };
        for (CustomItemIdentification identification : custom) {
            MatrixSlot slot = CompressionCraftListener.slotOf(Material.BONE_MEAL, 64, identification);

            assertTrue(slot.custom(), identification.toString());
            assertFalse(CondensedRecipe.CONDENSED_BONE_MEAL.match(Collections.nCopies(9, slot)).matched(),
                    identification.toString());
        }
    }

    @Test
    void aValidCondensedBoneMealIsTheRecipeResult() {
        assertTrue(listener.isRecipeResult(new CustomItemIdentification.Valid(CompressionItems.CONDENSED_BONE_MEAL)));
    }

    @Test
    void vanillaAndOtherResultsAreLeftToVanilla() {
        assertFalse(listener.isRecipeResult(new CustomItemIdentification.NotCustom()));
        assertFalse(listener.isRecipeResult(new CustomItemIdentification.Valid(TestCustomItems.TEST_CUSTOM_ITEM)));
        assertFalse(listener.isRecipeResult(new CustomItemIdentification.Outdated(CompressionItems.CONDENSED_BONE_MEAL, 0)));
    }

    @Test
    void nullDependenciesAreRejected() {
        CustomItemFactory factory = new CustomItemFactory(IDENTIFIER);

        assertThrows(NullPointerException.class, () -> new CompressionCraftListener(null, IDENTIFIER, factory));
        assertThrows(NullPointerException.class,
                () -> new CompressionCraftListener(CondensedRecipe.CONDENSED_BONE_MEAL, null, factory));
        assertThrows(NullPointerException.class,
                () -> new CompressionCraftListener(CondensedRecipe.CONDENSED_BONE_MEAL, IDENTIFIER, null));
    }
}
