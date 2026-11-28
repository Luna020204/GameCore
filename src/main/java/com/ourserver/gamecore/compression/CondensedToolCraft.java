package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemFactory;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Crafts condensed tools ({@link CondensedTools}). Condensed iron, gold and diamond are iron ingot,
 * gold ingot and diamond stacks underneath, so the vanilla tool recipe of that shape matches; this
 * offers the condensed tool instead. {@link CompressionItemGuard} lets exactly these grids through and
 * still refuses every other vanilla recipe that would use a condensed item.
 */
final class CondensedToolCraft implements Listener {

    private final CustomItemIdentifier identifier;
    private final CustomItemFactory factory;
    private final NamespacedKey damageKey;
    private final NamespacedKey speedKey;
    private final NamespacedKey miningKey;

    CondensedToolCraft(Plugin plugin, CustomItemIdentifier identifier, CustomItemFactory factory) {
        this.identifier = Objects.requireNonNull(identifier, "identifier");
        this.factory = Objects.requireNonNull(factory, "factory");
        this.damageKey = new NamespacedKey(plugin, "condensed_tool_damage");
        this.speedKey = new NamespacedKey(plugin, "condensed_tool_speed");
        this.miningKey = new NamespacedKey(plugin, "condensed_tool_mining");
    }

    /** The condensed tool these crafting-table slots make, if any. */
    static Optional<CondensedTools.Tool> recipe(ItemStack[] matrix, CustomItemIdentifier identifier) {
        if (matrix == null || matrix.length != 9) {
            return Optional.empty();
        }
        List<Optional<CondensedTools.Grade>> condensed = new ArrayList<>(9);
        List<CondensedTools.Slot> slots = new ArrayList<>(9);
        for (ItemStack item : matrix) {
            if (item == null || item.isEmpty()) {
                condensed.add(Optional.empty());
                slots.add(CondensedTools.Slot.EMPTY);
                continue;
            }
            CustomItemIdentification identification = identifier.identify(item);
            condensed.add(CondensedTools.gradeOf(identification));
            slots.add(identification instanceof CustomItemIdentification.NotCustom && item.getType() == Material.STICK
                    ? CondensedTools.Slot.STICK : CondensedTools.Slot.OTHER);
        }
        return CondensedTools.craft(condensed, slots);
    }

    // After the guard (LOW), which empties the result of any vanilla recipe holding a condensed item.
    @EventHandler(priority = EventPriority.HIGH)
    void onPrepareCraft(PrepareItemCraftEvent event) {
        recipe(event.getInventory().getMatrix(), identifier).ifPresent(tool -> event.getInventory().setResult(make(tool)));
    }

    /** A new condensed tool with its durability, attack, mining speed and borrowed look. */
    ItemStack make(CondensedTools.Tool tool) {
        ItemStack item = factory.create(tool.definition());
        item.editMeta(meta -> {
            if (meta instanceof Damageable damageable) {
                damageable.setMaxDamage(tool.grade().durability());
            }
            meta.addAttributeModifier(Attribute.ATTACK_DAMAGE, new AttributeModifier(damageKey, tool.attackDamage() - 1,
                    AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));
            meta.addAttributeModifier(Attribute.ATTACK_SPEED, new AttributeModifier(speedKey, tool.kind().attackSpeed() - 4,
                    AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));
            meta.addAttributeModifier(Attribute.MINING_EFFICIENCY, new AttributeModifier(miningKey, tool.grade().miningBonus(),
                    AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));
            meta.setItemModel(NamespacedKey.minecraft(tool.lookKey()));
        });
        return item;
    }
}
