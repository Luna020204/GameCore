package com.ourserver.gamecore.common.item;

import io.papermc.paper.persistence.PersistentDataContainerView;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import java.util.Objects;

/**
 * Writes custom item IDs to item PDC and identifies items from it. Use
 * {@link CustomItemFactory} to create new custom items.
 *
 * <p>Identification uses the PDC only, never the display name or lore, so a
 * renamed vanilla item is never treated as a custom item. Use it on the main
 * thread, like any other {@code ItemStack} access.
 *
 * <p>This is identification, not tamper-proofing. PDC values are plain,
 * unsigned data: anyone who can write item data (operators with
 * {@code /give}, creative mode, other plugins) can produce an item that
 * identifies as {@code Valid}, and a copy of a valid item is indistinguishable
 * from the original. Survival players cannot edit PDC, which is what this
 * check relies on.
 */
public final class CustomItemIdentifier {

    private final CustomItemRegistry registry;
    private final CustomItemKeys keys;

    public CustomItemIdentifier(CustomItemRegistry registry, CustomItemKeys keys) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.keys = Objects.requireNonNull(keys, "keys");
    }

    /**
     * Marks an existing item as the given definition, replacing any custom item
     * ID it had.
     *
     * @return false if the PDC could not be edited, for example on an empty stack
     */
    public boolean apply(ItemStack item, CustomItemDefinition definition) {
        Objects.requireNonNull(item, "item");
        requireRegistered(definition);

        if (item.getType() != definition.baseMaterial()) {
            throw new IllegalArgumentException(
                    "Item " + item.getType() + " is not the base material of "
                            + definition.id() + ": " + definition.baseMaterial()
            );
        }

        return item.editPersistentDataContainer(pdc -> {
            pdc.set(keys.itemId(), PersistentDataType.STRING, definition.id());
            pdc.set(keys.itemVersion(), PersistentDataType.INTEGER, definition.version());
        });
    }

    /** Identifies an item. A null item, such as an empty inventory slot, is {@code NotCustom}. */
    public CustomItemIdentification identify(ItemStack item) {
        if (item == null) {
            return new CustomItemIdentification.NotCustom();
        }

        PersistentDataContainerView pdc = item.getPersistentDataContainer();
        if (!pdc.has(keys.itemId())) {
            return new CustomItemIdentification.NotCustom();
        }

        // A value of another type under our key was not written by us.
        String rawId = pdc.has(keys.itemId(), PersistentDataType.STRING)
                ? pdc.get(keys.itemId(), PersistentDataType.STRING)
                : null;
        Integer storedVersion = pdc.has(keys.itemVersion(), PersistentDataType.INTEGER)
                ? pdc.get(keys.itemVersion(), PersistentDataType.INTEGER)
                : null;

        return classify(item.getType(), rawId, storedVersion);
    }

    // Everything after reading the PDC, kept separate so it can be tested without a server.
    CustomItemIdentification classify(Material type, String rawId, Integer storedVersion) {
        Objects.requireNonNull(type, "type");

        CustomItemDefinition definition;
        switch (registry.lookup(rawId)) {
            case CustomItemLookup.Malformed malformed -> {
                return new CustomItemIdentification.Malformed(malformed.rawId());
            }
            case CustomItemLookup.Unregistered unregistered -> {
                return new CustomItemIdentification.Unregistered(unregistered.id());
            }
            case CustomItemLookup.Valid valid -> definition = valid.definition();
        }

        if (type != definition.baseMaterial()) {
            return new CustomItemIdentification.MaterialMismatch(definition, type);
        }

        if (storedVersion == null || storedVersion < 1 || storedVersion > definition.version()) {
            return new CustomItemIdentification.InvalidVersion(definition, storedVersion);
        }
        if (storedVersion < definition.version()) {
            return new CustomItemIdentification.Outdated(definition, storedVersion);
        }
        return new CustomItemIdentification.Valid(definition);
    }

    void requireRegistered(CustomItemDefinition definition) {
        Objects.requireNonNull(definition, "definition");

        CustomItemDefinition registered = registry.find(definition.id()).orElse(null);
        if (registered != definition) {
            throw new IllegalArgumentException(
                    "Not the registered definition for " + definition.id() + ": " + definition
            );
        }
    }
}
