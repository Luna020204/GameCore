
package com.ourserver.gamecore.common.item;

import org.bukkit.Material;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A registered custom item type.
 *
 * <p>{@code version} is the current data version of this item type. It is
 * written to an item's PDC when the item is created, and an item whose stored
 * version is lower than this one was created under an older definition.
 *
 * <p>{@code id}, {@code baseMaterial} and {@code version} identify the item.
 * {@code appearance} is only applied when the item is created and is never
 * used for identification.
 *
 * <p>Whether {@code baseMaterial} is a usable item is checked by
 * {@link CustomItemRegistry} at registration, because that check needs the
 * server's registries. This record stays usable in plain unit tests.
 */
public record CustomItemDefinition(
        String id,
        Material baseMaterial,
        int version,
        CustomItemAppearance appearance
) {
    // Lowercase letter first, at most 64 characters. A subset of the
    // characters NamespacedKey allows, so new NamespacedKey(plugin, id) always works.
    private static final Pattern ID_PATTERN = Pattern.compile("[a-z][a-z0-9_]{0,63}");

    public CustomItemDefinition {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(baseMaterial, "baseMaterial");
        Objects.requireNonNull(appearance, "appearance");

        if (!isValidId(id)) {
            throw new IllegalArgumentException(
                    "Invalid item ID: \"" + id + "\" (expected " + ID_PATTERN.pattern() + ")"
            );
        }

        if (version < 1) {
            throw new IllegalArgumentException(
                    "Version must be >= 1 for item " + id + ": " + version
            );
        }

        if (baseMaterial.isLegacy()) {
            throw new IllegalArgumentException(
                    "Legacy base material for item " + id + ": " + baseMaterial
            );
        }
    }

    /** A definition with the vanilla name and no lore. */
    public CustomItemDefinition(String id, Material baseMaterial, int version) {
        this(id, baseMaterial, version, CustomItemAppearance.NONE);
    }

    public static boolean isValidId(String id) {
        return id != null && ID_PATTERN.matcher(id).matches();
    }
}
