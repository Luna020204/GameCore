package com.ourserver.gamecore.common.item;

import net.kyori.adventure.text.Component;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * How a custom item looks when {@link CustomItemFactory} creates it. Purely
 * cosmetic: identification never reads the name, lore or model.
 *
 * <p>The name goes into the item's {@code item_name}, so renaming the item in
 * an anvil only overrides what players see. A null name keeps the vanilla name.
 * {@code enchantGlint} shows the enchantment glint without adding an enchantment.
 * {@code modelKey}, when set, is written as the item's {@code custom_model_data}
 * string: a resource pack can draw the item with its own model for that string,
 * and without the pack the item keeps its vanilla look.
 */
public record CustomItemAppearance(
        Component name,
        List<Component> lore,
        boolean enchantGlint,
        String modelKey
) {
    public static final CustomItemAppearance NONE = new CustomItemAppearance(null, List.of());

    public CustomItemAppearance {
        lore = List.copyOf(Objects.requireNonNull(lore, "lore"));
        if (modelKey != null && modelKey.isBlank()) {
            throw new IllegalArgumentException("A model key must not be blank");
        }
    }

    /** An appearance without a model key. */
    public CustomItemAppearance(Component name, List<Component> lore, boolean enchantGlint) {
        this(name, lore, enchantGlint, null);
    }

    /** An appearance without the enchantment glint or a model key. */
    public CustomItemAppearance(Component name, List<Component> lore) {
        this(name, lore, false, null);
    }

    public static CustomItemAppearance of(Component name, Component... lore) {
        Objects.requireNonNull(name, "name");
        return new CustomItemAppearance(name, Arrays.asList(lore));
    }

    /** The same appearance with the enchantment glint. */
    public CustomItemAppearance withEnchantGlint() {
        return new CustomItemAppearance(name, lore, true, modelKey);
    }

    /** The same appearance with {@code key} as its {@code custom_model_data} string, such as {@code "slabbyte:sell_terminal_mk1"}. */
    public CustomItemAppearance withModel(String key) {
        return new CustomItemAppearance(name, lore, enchantGlint, Objects.requireNonNull(key, "key"));
    }

    /** True if the factory has nothing to apply, so the item keeps its vanilla look. */
    public boolean isVanilla() {
        return name == null && lore.isEmpty() && !enchantGlint && modelKey == null;
    }
}
