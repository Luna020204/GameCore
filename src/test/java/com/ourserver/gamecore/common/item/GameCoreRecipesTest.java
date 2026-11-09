package com.ourserver.gamecore.common.item;

import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameCoreRecipesTest {

    @Test
    void namespaceIsThePluginKeyNamespace() {
        // NamespacedKey(plugin, key) lowercases the plugin name; PluginDescriptorTest pins the name.
        assertEquals("gamecore", GameCoreRecipes.NAMESPACE);
        assertEquals("GameCore".toLowerCase(Locale.ROOT), GameCoreRecipes.NAMESPACE);
    }

    @Test
    void gameCoreKeysAreRecognised() {
        assertTrue(GameCoreRecipes.isGameCoreKey(new NamespacedKey("gamecore", "terminal_frame")));
        assertTrue(GameCoreRecipes.isGameCoreKey(new NamespacedKey("gamecore", "auto_sell_terminal")));
    }

    @Test
    void vanillaAndOtherPluginKeysAreNot() {
        assertFalse(GameCoreRecipes.isGameCoreKey(NamespacedKey.minecraft("bone_block")));
        assertFalse(GameCoreRecipes.isGameCoreKey(new NamespacedKey("otherplugin", "terminal_frame")));
        assertFalse(GameCoreRecipes.isGameCoreKey(null));
    }

    @Test
    void aMissingRecipeIsNotAGameCoreRecipe() {
        assertFalse(GameCoreRecipes.isGameCoreRecipe(null));
    }
}
