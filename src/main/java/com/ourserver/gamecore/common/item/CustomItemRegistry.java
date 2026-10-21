
package com.ourserver.gamecore.common.item;

import org.bukkit.Material;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Immutable set of custom item definitions. Build it once in {@code onEnable}
 * with {@link #builder()}; after that it is safe to read from any thread.
 */
public final class CustomItemRegistry {

    private final Map<String, CustomItemDefinition> definitions;
    private final List<CustomItemDefinition> ordered;

    private CustomItemRegistry(Map<String, CustomItemDefinition> definitions) {
        this.definitions = Map.copyOf(definitions);
        this.ordered = List.copyOf(definitions.values());
    }

    public static Builder builder() {
        return new Builder(CustomItemRegistry::isUsableBaseMaterial);
    }

    // For unit tests: Material.isAir() and isItem() need the server's registries.
    static Builder builder(Predicate<Material> baseMaterialCheck) {
        return new Builder(baseMaterialCheck);
    }

    private static boolean isUsableBaseMaterial(Material material) {
        return !material.isAir() && material.isItem();
    }

    public Optional<CustomItemDefinition> find(String id) {
        Objects.requireNonNull(id, "id");
        return Optional.ofNullable(definitions.get(id));
    }

    public CustomItemLookup lookup(String rawId) {
        if (!CustomItemDefinition.isValidId(rawId)) {
            return new CustomItemLookup.Malformed(rawId);
        }

        CustomItemDefinition definition = definitions.get(rawId);
        if (definition == null) {
            return new CustomItemLookup.Unregistered(rawId);
        }
        return new CustomItemLookup.Valid(definition);
    }

    /** All definitions in registration order. */
    public List<CustomItemDefinition> getAll() {
        return ordered;
    }

    public static final class Builder {

        private final Predicate<Material> baseMaterialCheck;
        private final Map<String, CustomItemDefinition> definitions =
                new LinkedHashMap<>();

        private Builder(Predicate<Material> baseMaterialCheck) {
            this.baseMaterialCheck = Objects.requireNonNull(baseMaterialCheck, "baseMaterialCheck");
        }

        public Builder register(CustomItemDefinition definition) {
            Objects.requireNonNull(definition, "definition");

            if (!baseMaterialCheck.test(definition.baseMaterial())) {
                throw new IllegalArgumentException(
                        "Base material is not a usable item for " + definition.id()
                                + ": " + definition.baseMaterial()
                );
            }

            CustomItemDefinition existing =
                    definitions.putIfAbsent(definition.id(), definition);
            if (existing != null) {
                throw new IllegalArgumentException(
                        "Duplicate custom item ID: " + definition.id()
                                + " (already registered as " + existing + ")"
                );
            }
            return this;
        }

        public CustomItemRegistry build() {
            return new CustomItemRegistry(definitions);
        }
    }
}
