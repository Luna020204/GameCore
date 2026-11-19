package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import com.ourserver.gamecore.common.item.CustomItemKeys;
import com.ourserver.gamecore.common.item.TestCustomItems;
import com.ourserver.gamecore.common.item.TestRegistries;
import com.ourserver.gamecore.compression.CompressionItems;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers the recipe data and the ingredient rule. Adding the recipe and crafting with it need a
 * running server and are checked on a real server.
 */
class AutoSellTerminalRecipeTest {

    private static final CustomItemIdentification FRAME =
            new CustomItemIdentification.Valid(TerminalItems.TERMINAL_FRAME);
    private static final CustomItemIdentification CONDENSED =
            new CustomItemIdentification.Valid(CompressionItems.CONDENSED_BONE_MEAL);
    private static final CustomItemIdentification VANILLA = new CustomItemIdentification.NotCustom();

    @Test
    void ingredientsAreFrameAndCondensedBoneMealMaterials() {
        assertEquals(List.of(Material.IRON_BARS, Material.BONE_MEAL), AutoSellTerminalRecipe.INGREDIENTS);
    }

    @Test
    void recipeKeyIsAValidKeyAndMatchesTheItemId() {
        assertEquals("gamecore:auto_sell_terminal",
                new NamespacedKey("gamecore", AutoSellTerminalRecipe.KEY).toString());
        assertEquals(TerminalItems.AUTO_SELL_TERMINAL.id(), AutoSellTerminalRecipe.KEY);
    }

    @Test
    void frameAndCondensedBoneMealInEitherOrderAreAccepted() {
        assertTrue(AutoSellTerminalRecipe.acceptsIngredients(List.of(FRAME, CONDENSED)));
        assertTrue(AutoSellTerminalRecipe.acceptsIngredients(List.of(CONDENSED, FRAME)));
    }

    @Test
    void plainIronBarsOrBoneMealAreRefused() {
        assertFalse(AutoSellTerminalRecipe.acceptsIngredients(List.of(VANILLA, CONDENSED)), "plain iron bars");
        assertFalse(AutoSellTerminalRecipe.acceptsIngredients(List.of(FRAME, VANILLA)), "plain bone meal");
        assertFalse(AutoSellTerminalRecipe.acceptsIngredients(List.of(VANILLA, VANILLA)));
    }

    @Test
    void damagedIngredientsAreRefused() {
        assertFalse(AutoSellTerminalRecipe.acceptsIngredients(List.of(
                new CustomItemIdentification.Outdated(TerminalItems.TERMINAL_FRAME, 0), CONDENSED)));
        assertFalse(AutoSellTerminalRecipe.acceptsIngredients(List.of(
                FRAME, new CustomItemIdentification.InvalidVersion(CompressionItems.CONDENSED_BONE_MEAL, null))));
        assertFalse(AutoSellTerminalRecipe.acceptsIngredients(List.of(
                FRAME, new CustomItemIdentification.Valid(TestCustomItems.TEST_CUSTOM_ITEM))));
    }

    @Test
    void anythingButExactlyTwoSlotsIsRefused() {
        assertFalse(AutoSellTerminalRecipe.acceptsIngredients(List.of()));
        assertFalse(AutoSellTerminalRecipe.acceptsIngredients(List.of(FRAME)));
        assertFalse(AutoSellTerminalRecipe.acceptsIngredients(List.of(FRAME, FRAME)));
        assertFalse(AutoSellTerminalRecipe.acceptsIngredients(List.of(CONDENSED, CONDENSED)));
        assertFalse(AutoSellTerminalRecipe.acceptsIngredients(List.of(FRAME, CONDENSED, VANILLA)));
    }

    @Test
    void acceptsIngredientsRejectsNull() {
        assertThrows(NullPointerException.class, () -> AutoSellTerminalRecipe.acceptsIngredients(null));
    }

    @Test
    void listenerRejectsNullDependencies() {
        CustomItemIdentifier identifier = new CustomItemIdentifier(
                TestRegistries.builderWithoutMaterialCheck().build(),
                new CustomItemKeys(new NamespacedKey("gamecore", CustomItemKeys.ITEM_ID),
                        new NamespacedKey("gamecore", CustomItemKeys.ITEM_VERSION)));
        NamespacedKey key = new NamespacedKey("gamecore", AutoSellTerminalRecipe.KEY);

        assertThrows(NullPointerException.class, () -> new AutoSellTerminalCraftListener(null, identifier));
        assertThrows(NullPointerException.class, () -> new AutoSellTerminalCraftListener(key, null));
    }
}
