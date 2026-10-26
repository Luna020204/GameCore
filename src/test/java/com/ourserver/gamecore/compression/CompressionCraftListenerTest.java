package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemFactory;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import com.ourserver.gamecore.common.item.CustomItemKeys;
import com.ourserver.gamecore.common.item.TestCustomItems;
import com.ourserver.gamecore.common.item.TestRegistries;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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

    // The decisions under test never touch the plugin.
    private static final Plugin PLUGIN = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(),
            new Class<?>[] {Plugin.class}, (proxy, method, args) -> {
                throw new UnsupportedOperationException(method.getName());
            });

    private final CompressionCraftListener listener = new CompressionCraftListener(PLUGIN,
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

        CondensedRecipe recipe = CondensedRecipe.CONDENSED_BONE_MEAL;

        assertThrows(NullPointerException.class, () -> new CompressionCraftListener(null, recipe, IDENTIFIER, factory));
        assertThrows(NullPointerException.class, () -> new CompressionCraftListener(PLUGIN, null, IDENTIFIER, factory));
        assertThrows(NullPointerException.class, () -> new CompressionCraftListener(PLUGIN, recipe, null, factory));
        assertThrows(NullPointerException.class, () -> new CompressionCraftListener(PLUGIN, recipe, IDENTIFIER, null));
    }

    @Test
    void plainClicksCraftOntoTheCursor() {
        assertEquals(CompressionCraftListener.Target.CURSOR, CompressionCraftListener.targetOf(ClickType.LEFT));
        assertEquals(CompressionCraftListener.Target.CURSOR, CompressionCraftListener.targetOf(ClickType.RIGHT));
    }

    @Test
    void shiftClicksCraftIntoTheInventory() {
        assertEquals(CompressionCraftListener.Target.INVENTORY, CompressionCraftListener.targetOf(ClickType.SHIFT_LEFT));
        assertEquals(CompressionCraftListener.Target.INVENTORY, CompressionCraftListener.targetOf(ClickType.SHIFT_RIGHT));
    }

    @Test
    void otherClicksDoNotCraft() {
        for (ClickType click : ClickType.values()) {
            if (click != ClickType.LEFT && click != ClickType.RIGHT
                    && click != ClickType.SHIFT_LEFT && click != ClickType.SHIFT_RIGHT) {
                assertNull(CompressionCraftListener.targetOf(click), click.name());
            }
        }
    }

    @Test
    void clicksOnTheCondensedResultAreCancelled() {
        assertTrue(CompressionCraftListener.cancelsClick(true, true));
    }

    @Test
    void clicksOnVanillaResultsAndOtherSlotsAreLeftAlone() {
        assertFalse(CompressionCraftListener.cancelsClick(true, false), "a vanilla bone block result");
        assertFalse(CompressionCraftListener.cancelsClick(false, true), "a grid slot while the result shows");
        assertFalse(CompressionCraftListener.cancelsClick(false, false));
    }
}
