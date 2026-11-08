package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.common.item.CustomItemIdentification;
import org.bukkit.Material;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The Terminal Frame crafting table recipe (GC-303), as plain data so it can be tested without
 * a server. {@link TerminalModule} turns it into a shaped recipe.
 *
 * <pre>
 * Iron Block  | Redstone Dust        | Iron Block
 * Hopper      | Chest                | Hopper
 * Gold Ingot  | Redstone Comparator  | Gold Ingot
 * </pre>
 *
 * Vanilla consumes one item per slot and handles shift-click crafting. Only vanilla items count:
 * a GameCore custom item of the same material (a future condensed iron is an IRON_BLOCK) must
 * not be used up as a plain one, so {@link TerminalFrameCraftListener} refuses any grid holding
 * a custom item. A vanilla item renamed in an anvil is still vanilla.
 */
public final class TerminalFrameRecipe {

    /** The recipe key under the plugin's namespace. */
    public static final String KEY = "terminal_frame";

    public static final List<String> SHAPE = List.of(
            "IRI",
            "HCH",
            "GPG");

    public static final Map<Character, Material> INGREDIENTS = Map.of(
            'I', Material.IRON_BLOCK,
            'R', Material.REDSTONE,
            'H', Material.HOPPER,
            'C', Material.CHEST,
            'G', Material.GOLD_INGOT,
            'P', Material.COMPARATOR);

    private TerminalFrameRecipe() {
    }

    /** Only vanilla items may be crafted into a frame; empty slots are passed as NotCustom. */
    public static boolean acceptsIngredients(Stream<CustomItemIdentification> identifications) {
        return identifications.allMatch(identification -> identification instanceof CustomItemIdentification.NotCustom);
    }
}
