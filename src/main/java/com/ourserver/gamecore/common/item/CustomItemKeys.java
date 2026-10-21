package com.ourserver.gamecore.common.item;

import org.bukkit.NamespacedKey;
import org.bukkit.plugin.Plugin;
import java.util.Objects;

/**
 * The PDC keys that mark an item as one of our custom items. Create them once
 * in {@code onEnable} with {@link #forPlugin(Plugin)}.
 *
 * <p>The stored values are permanent: renaming a key orphans every item
 * already handed out.
 */
public record CustomItemKeys(
        NamespacedKey itemId,
        NamespacedKey itemVersion
) {
    public static final String ITEM_ID = "item_id";
    public static final String ITEM_VERSION = "item_version";

    public CustomItemKeys {
        Objects.requireNonNull(itemId, "itemId");
        Objects.requireNonNull(itemVersion, "itemVersion");

        if (itemId.equals(itemVersion)) {
            throw new IllegalArgumentException(
                    "itemId and itemVersion must be different keys: " + itemId
            );
        }
    }

    public static CustomItemKeys forPlugin(Plugin plugin) {
        Objects.requireNonNull(plugin, "plugin");
        return new CustomItemKeys(
                new NamespacedKey(plugin, ITEM_ID),
                new NamespacedKey(plugin, ITEM_VERSION)
        );
    }
}
