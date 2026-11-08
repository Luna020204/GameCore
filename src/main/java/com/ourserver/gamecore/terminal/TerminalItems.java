package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.common.item.CustomItemAppearance;
import com.ourserver.gamecore.common.item.CustomItemDefinition;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemProvider;
import com.ourserver.gamecore.common.item.CustomItemRegistry;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import java.util.List;
import java.util.Objects;

/**
 * The custom item definitions of the terminal module. {@link #registerItems} is its
 * {@link CustomItemProvider}.
 *
 * <p>The Terminal Frame is IRON_BARS underneath. {@link TerminalItemGuard} blocks placing it, so
 * its PDC is never lost to a placed block, and keeps it out of vanilla crafting.
 */
public final class TerminalItems {

    public static final CustomItemDefinition TERMINAL_FRAME = new CustomItemDefinition(
            "terminal_frame",
            Material.IRON_BARS,
            1,
            CustomItemAppearance.of(
                    Component.text("Terminal Frame", NamedTextColor.WHITE)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("Auto-Sell Terminal 재료", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false)));

    private static final List<CustomItemDefinition> DEFINITIONS = List.of(TERMINAL_FRAME);

    private TerminalItems() {
    }

    /** All terminal definitions, in registration order. */
    public static List<CustomItemDefinition> definitions() {
        return DEFINITIONS;
    }

    /** The {@link CustomItemProvider} for terminals: {@code TerminalItems::registerItems}. */
    public static void registerItems(CustomItemRegistry.Builder builder) {
        Objects.requireNonNull(builder, "builder");
        DEFINITIONS.forEach(builder::register);
    }

    /**
     * Whether an identification names a terminal item, damaged or not. Outdated, wrong-version
     * and wrong-material copies are terminal items too, so the guard keeps them out of vanilla
     * use as well.
     */
    public static boolean isTerminalItem(CustomItemIdentification identification) {
        Objects.requireNonNull(identification, "identification");
        CustomItemDefinition definition = switch (identification) {
            case CustomItemIdentification.Valid valid -> valid.definition();
            case CustomItemIdentification.Outdated outdated -> outdated.definition();
            case CustomItemIdentification.InvalidVersion invalid -> invalid.definition();
            case CustomItemIdentification.MaterialMismatch mismatch -> mismatch.definition();
            case CustomItemIdentification.NotCustom notCustom -> null;
            case CustomItemIdentification.Malformed malformed -> null;
            case CustomItemIdentification.Unregistered unregistered -> null;
        };
        return definition != null && DEFINITIONS.contains(definition);
    }
}
