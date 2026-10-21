package com.ourserver.gamecore.common.item;

import org.bukkit.Material;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * The custom item services of one plugin run, shared by every feature module.
 *
 * <p>Lifecycle, all inside {@code GameCore#onEnable}:
 * <ol>
 *   <li>Collect: every {@link CustomItemProvider} registers its definitions,
 *       in the order given. A duplicate ID across modules fails startup.</li>
 *   <li>Freeze: the registry is built once and cannot change afterwards.</li>
 *   <li>Wire: the identifier and factory are created on the frozen registry.</li>
 *   <li>Use: commands, listeners and feature modules receive this object
 *       through their constructors.</li>
 * </ol>
 * There is no static instance; {@code GameCore} owns the only one.
 */
public record CustomItems(
        CustomItemKeys keys,
        CustomItemRegistry registry,
        CustomItemIdentifier identifier,
        CustomItemFactory factory
) {
    public CustomItems {
        Objects.requireNonNull(keys, "keys");
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(identifier, "identifier");
        Objects.requireNonNull(factory, "factory");
    }

    public static CustomItems create(CustomItemKeys keys, List<CustomItemProvider> providers) {
        return create(keys, providers, CustomItemRegistry.builder());
    }

    // For unit tests: the real base material check needs a running server.
    static CustomItems create(CustomItemKeys keys, List<CustomItemProvider> providers,
                              Predicate<Material> baseMaterialCheck) {
        return create(keys, providers, CustomItemRegistry.builder(baseMaterialCheck));
    }

    private static CustomItems create(CustomItemKeys keys, List<CustomItemProvider> providers,
                                      CustomItemRegistry.Builder builder) {
        Objects.requireNonNull(keys, "keys");
        Objects.requireNonNull(providers, "providers");

        providers.forEach(provider -> provider.registerItems(builder));
        CustomItemRegistry registry = builder.build();
        CustomItemIdentifier identifier = new CustomItemIdentifier(registry, keys);
        return new CustomItems(keys, registry, identifier, new CustomItemFactory(identifier));
    }
}
