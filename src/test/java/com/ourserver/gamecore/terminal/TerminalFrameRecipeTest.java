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

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers the recipe data and the ingredient rule. Adding the recipe and crafting with it need a
 * running server and are checked on a real server.
 */
class TerminalFrameRecipeTest {

    private static final CustomItemIdentification VANILLA = new CustomItemIdentification.NotCustom();

    @Test
    void shapeIsTheGddLayout() {
        assertEquals(List.of(
                List.of(Material.IRON_BLOCK, Material.REDSTONE, Material.IRON_BLOCK),
                List.of(Material.HOPPER, Material.CHEST, Material.HOPPER),
                List.of(Material.GOLD_INGOT, Material.COMPARATOR, Material.GOLD_INGOT)),
                TerminalFrameRecipe.SHAPE.stream()
                        .map(row -> row.chars().mapToObj(c -> TerminalFrameRecipe.INGREDIENTS.get((char) c)).toList())
                        .toList());
    }

    @Test
    void shapeIsAFull3x3Grid() {
        assertEquals(3, TerminalFrameRecipe.SHAPE.size());
        TerminalFrameRecipe.SHAPE.forEach(row -> assertEquals(3, row.length(), row));
    }

    @Test
    void everySymbolHasAnIngredientAndEveryIngredientIsUsed() {
        Set<Character> symbols = new HashSet<>();
        TerminalFrameRecipe.SHAPE.forEach(row -> row.chars().forEach(c -> symbols.add((char) c)));

        assertEquals(TerminalFrameRecipe.INGREDIENTS.keySet(), symbols);
    }

    @Test
    void recipeKeyIsAValidKeyAndMatchesTheItemId() {
        assertEquals("gamecore:terminal_frame", new NamespacedKey("gamecore", TerminalFrameRecipe.KEY).toString());
        assertEquals(TerminalItems.TERMINAL_FRAME.id(), TerminalFrameRecipe.KEY);
    }

    @Test
    void recipeDataCannotBeChanged() {
        assertThrows(UnsupportedOperationException.class, () -> TerminalFrameRecipe.SHAPE.clear());
        assertThrows(UnsupportedOperationException.class, () -> TerminalFrameRecipe.INGREDIENTS.clear());
    }

    @Test
    void vanillaIngredientsAreAccepted() {
        assertTrue(TerminalFrameRecipe.acceptsIngredients(Stream.of(VANILLA, VANILLA, VANILLA)));
    }

    @Test
    void anyCustomItemRefusesTheGrid() {
        CustomItemIdentification[] custom = {
                new CustomItemIdentification.Valid(CompressionItems.CONDENSED_BONE_MEAL),
                new CustomItemIdentification.Valid(TestCustomItems.TEST_CUSTOM_ITEM),
                new CustomItemIdentification.Valid(TerminalItems.TERMINAL_FRAME),
                new CustomItemIdentification.Outdated(TerminalItems.TERMINAL_FRAME, 0),
                new CustomItemIdentification.Malformed("x"),
                new CustomItemIdentification.Unregistered("condensed_iron"),
        };
        for (CustomItemIdentification identification : custom) {
            assertFalse(TerminalFrameRecipe.acceptsIngredients(Stream.of(VANILLA, identification, VANILLA)),
                    identification.toString());
        }
    }

    @Test
    void listenerAndGuardRejectNullDependencies() {
        CustomItemIdentifier identifier = new CustomItemIdentifier(
                TestRegistries.builderWithoutMaterialCheck().build(),
                new CustomItemKeys(new NamespacedKey("gamecore", CustomItemKeys.ITEM_ID),
                        new NamespacedKey("gamecore", CustomItemKeys.ITEM_VERSION)));
        NamespacedKey key = new NamespacedKey("gamecore", TerminalFrameRecipe.KEY);

        assertThrows(NullPointerException.class, () -> new TerminalFrameCraftListener(null, identifier));
        assertThrows(NullPointerException.class, () -> new TerminalFrameCraftListener(key, null));
        assertThrows(NullPointerException.class, () -> new TerminalItemGuard(null));
    }
}
