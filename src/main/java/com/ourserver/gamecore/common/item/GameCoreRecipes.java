package com.ourserver.gamecore.common.item;

import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.Recipe;
import java.util.Locale;

/**
 * Tells GameCore's own crafting recipes apart from vanilla and other plugins' recipes.
 *
 * <p>The item guards keep custom items out of vanilla crafting. A GameCore recipe that takes
 * custom items as input (the Auto-Sell Terminal takes a Terminal Frame and a Condensed Bone
 * Meal) is let through by them, so <b>every GameCore recipe must check its own ingredients</b>
 * with {@link CustomItemIdentifier} in its craft listener.
 */
public final class GameCoreRecipes {

    /**
     * The namespace of keys made with {@code new NamespacedKey(plugin, ...)}: the plugin name
     * from plugin.yml, lowercased.
     */
    public static final String NAMESPACE = "GameCore".toLowerCase(Locale.ROOT);

    private GameCoreRecipes() {
    }

    /** Whether a recipe is one of GameCore's. Recipes without a key are not. */
    public static boolean isGameCoreRecipe(Recipe recipe) {
        return recipe instanceof Keyed keyed && isGameCoreKey(keyed.getKey());
    }

    static boolean isGameCoreKey(NamespacedKey key) {
        return key != null && NAMESPACE.equals(key.getNamespace());
    }
}
