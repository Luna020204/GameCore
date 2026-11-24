package com.ourserver.gamecore.common.item;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.CustomModelData;
import org.bukkit.inventory.ItemStack;
import java.util.Objects;

/**
 * Creates custom items: the base material, the {@link CustomItemAppearance},
 * and the PDC written by {@link CustomItemIdentifier#apply}. Every created item
 * is identified again before it is returned, so a stack that would not be
 * recognised never leaves the factory.
 *
 * <p>Use it on the main thread, like any other {@code ItemStack} access.
 */
public final class CustomItemFactory {

    private final CustomItemIdentifier identifier;

    public CustomItemFactory(CustomItemIdentifier identifier) {
        this.identifier = Objects.requireNonNull(identifier, "identifier");
    }

    public ItemStack create(CustomItemDefinition definition) {
        return create(definition, 1);
    }

    /**
     * @throws IllegalArgumentException if the definition is not the registered
     *         one, or {@code amount} is not between 1 and the max stack size
     * @throws IllegalStateException if the created item does not identify as valid
     */
    public ItemStack create(CustomItemDefinition definition, int amount) {
        identifier.requireRegistered(definition);
        if (amount < 1) {
            throw new IllegalArgumentException("Amount must be >= 1 for " + definition.id() + ": " + amount);
        }

        ItemStack item = ItemStack.of(definition.baseMaterial(), amount);
        if (amount > item.getMaxStackSize()) {
            throw new IllegalArgumentException(
                    "Amount " + amount + " is over the max stack size " + item.getMaxStackSize()
                            + " of " + definition.id()
            );
        }

        CustomItemAppearance appearance = definition.appearance();
        if (!appearance.isVanilla()) {
            item.editMeta(meta -> {
                if (appearance.name() != null) {
                    meta.itemName(appearance.name());
                }
                if (!appearance.lore().isEmpty()) {
                    meta.lore(appearance.lore());
                }
                if (appearance.enchantGlint()) {
                    meta.setEnchantmentGlintOverride(true);
                }
            });
            if (appearance.modelKey() != null) {
                item.setData(DataComponentTypes.CUSTOM_MODEL_DATA,
                        CustomModelData.customModelData().addString(appearance.modelKey()).build());
            }
        }

        if (!identifier.apply(item, definition)) {
            throw new IllegalStateException("Could not write PDC for custom item " + definition.id());
        }

        CustomItemIdentification result = identifier.identify(item);
        if (!result.equals(new CustomItemIdentification.Valid(definition))) {
            throw new IllegalStateException("Created " + definition.id() + " identifies as " + result);
        }
        return item;
    }
}
