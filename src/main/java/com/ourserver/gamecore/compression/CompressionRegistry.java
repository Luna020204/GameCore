package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemDefinition;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Finds the compression variant behind a condensed item, by its custom item ID.
 *
 * <p>An item counts as a condensed item when its identification names a condensed
 * definition, whether or not that item is fully valid: {@code Valid}, {@code Outdated},
 * {@code InvalidVersion} and {@code MaterialMismatch} all do. A damaged or outdated condensed
 * item still stands for raw resources, so it must not be treated as a vanilla item.
 * {@code NotCustom}, {@code Malformed}, {@code Unregistered} and other modules' items are not
 * condensed items.
 *
 * <p>Immutable once built; safe to share.
 */
public final class CompressionRegistry {

    private final Map<String, CompressionVariant> variantsById;
    private final List<String> ids;

    /** A registry of the given condensed definitions, keyed by variant. */
    public CompressionRegistry(Map<CompressionVariant, CustomItemDefinition> definitions) {
        Objects.requireNonNull(definitions, "definitions");
        Map<String, CompressionVariant> byId = new LinkedHashMap<>();
        definitions.forEach((variant, definition) -> {
            Objects.requireNonNull(variant, "variant");
            Objects.requireNonNull(definition, "definition");
            CompressionVariant existing = byId.putIfAbsent(definition.id(), variant);
            if (existing != null) {
                throw new IllegalArgumentException("Condensed item ID " + definition.id()
                        + " is used by both " + existing + " and " + variant);
            }
        });
        this.variantsById = Map.copyOf(byId);
        this.ids = List.copyOf(byId.keySet());
    }

    /** The registry of every enabled condensed item. */
    public static CompressionRegistry ofEnabled() {
        return new CompressionRegistry(CompressionItems.definitions());
    }

    /** The variant whose condensed item has this custom item ID. */
    public Optional<CompressionVariant> findById(String id) {
        Objects.requireNonNull(id, "id");
        return Optional.ofNullable(variantsById.get(id));
    }

    /**
     * The variant of a condensed item, or empty if the identification is not a condensed item.
     * See the class description for which results count.
     */
    public Optional<CompressionVariant> variantOf(CustomItemIdentification identification) {
        Objects.requireNonNull(identification, "identification");
        return definitionOf(identification).flatMap(definition -> findById(definition.id()));
    }

    /** True if the identification is a condensed item, valid or not. */
    public boolean isCondensedItem(CustomItemIdentification identification) {
        return variantOf(identification).isPresent();
    }

    /** All condensed item IDs known to this registry, in the order they were given. */
    public List<String> ids() {
        return ids;
    }

    // The definition an identification names, for the results that carry one.
    private static Optional<CustomItemDefinition> definitionOf(CustomItemIdentification identification) {
        return switch (identification) {
            case CustomItemIdentification.Valid valid -> Optional.of(valid.definition());
            case CustomItemIdentification.Outdated outdated -> Optional.of(outdated.definition());
            case CustomItemIdentification.InvalidVersion invalid -> Optional.of(invalid.definition());
            case CustomItemIdentification.MaterialMismatch mismatch -> Optional.of(mismatch.definition());
            case CustomItemIdentification.NotCustom notCustom -> Optional.empty();
            case CustomItemIdentification.Malformed malformed -> Optional.empty();
            case CustomItemIdentification.Unregistered unregistered -> Optional.empty();
        };
    }
}
