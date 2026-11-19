package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.compression.CompressionItems;
import org.bukkit.Material;
import java.util.List;
import java.util.Objects;

/**
 * The Auto-Sell Terminal crafting recipe (GC-304), as plain data so it can be tested without a
 * server: Terminal Frame ×1 + Condensed Bone Meal ×1, anywhere in the grid, makes one Auto-Sell
 * Terminal. {@link TerminalModule} turns it into a shapeless recipe.
 *
 * <p>The shapeless recipe matches by material (IRON_BARS + BONE_MEAL), so it would also match
 * plain iron bars and plain bone meal. {@link AutoSellTerminalCraftListener} therefore accepts the
 * grid only when it holds exactly one valid Terminal Frame stack and one valid Condensed Bone
 * Meal stack. Outdated or otherwise damaged copies are refused. Vanilla consumes one item from
 * each slot; a stack is one kind of item, so shift-click crafting from stacks stays valid.
 */
public final class AutoSellTerminalRecipe {

    /** The recipe key under the plugin's namespace. */
    public static final String KEY = "auto_sell_terminal";

    /** The materials the shapeless recipe matches, one of each. */
    public static final List<Material> INGREDIENTS = List.of(
            TerminalItems.TERMINAL_FRAME.baseMaterial(),
            CompressionItems.CONDENSED_BONE_MEAL.baseMaterial());

    private static final CustomItemIdentification FRAME =
            new CustomItemIdentification.Valid(TerminalItems.TERMINAL_FRAME);
    private static final CustomItemIdentification CONDENSED =
            new CustomItemIdentification.Valid(CompressionItems.CONDENSED_BONE_MEAL);

    private AutoSellTerminalRecipe() {
    }

    /**
     * Whether the non-empty slots of a grid make an Auto-Sell Terminal: exactly two, one valid
     * Terminal Frame and one valid Condensed Bone Meal, in any order.
     */
    public static boolean acceptsIngredients(List<CustomItemIdentification> nonEmptySlots) {
        Objects.requireNonNull(nonEmptySlots, "nonEmptySlots");
        return nonEmptySlots.size() == 2
                && nonEmptySlots.contains(FRAME)
                && nonEmptySlots.contains(CONDENSED);
    }
}
