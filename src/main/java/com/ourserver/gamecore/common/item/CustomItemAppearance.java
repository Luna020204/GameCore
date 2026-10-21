package com.ourserver.gamecore.common.item;

import net.kyori.adventure.text.Component;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * How a custom item looks when {@link CustomItemFactory} creates it. Purely
 * cosmetic: identification never reads the name or lore.
 *
 * <p>The name goes into the item's {@code item_name}, so renaming the item in
 * an anvil only overrides what players see. A null name keeps the vanilla name.
 */
public record CustomItemAppearance(
        Component name,
        List<Component> lore
) {
    public static final CustomItemAppearance NONE = new CustomItemAppearance(null, List.of());

    public CustomItemAppearance {
        lore = List.copyOf(Objects.requireNonNull(lore, "lore"));
    }

    public static CustomItemAppearance of(Component name, Component... lore) {
        Objects.requireNonNull(name, "name");
        return new CustomItemAppearance(name, Arrays.asList(lore));
    }
}
