package com.ourserver.gamecore.terminal;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.inventory.Inventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataHolder;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reads and writes {@link TerminalBlockData} on placed barrels. Main thread only.
 *
 * <p>Reads use the live block entity ({@code getState(false)}), so the many checks made for
 * hoppers and explosions do not copy the barrel each time.
 */
final class TerminalBlocks {

    private static final List<String> FIELDS = List.of(TerminalBlockData.FORMAT, TerminalBlockData.TERMINAL_ID,
            TerminalBlockData.REGISTERED_OWNER, TerminalBlockData.PAYOUT_RECIPIENT, TerminalBlockData.PLACED_AT);

    private final Map<String, NamespacedKey> keys = new HashMap<>();

    TerminalBlocks(Plugin plugin) {
        Objects.requireNonNull(plugin, "plugin");
        FIELDS.forEach(field -> keys.put(field, new NamespacedKey(plugin, field)));
    }

    /** What a block holds: {@code NotTerminal} for anything but a marked barrel. */
    TerminalBlockData.Decoded read(Block block) {
        if (block.getType() != Material.BARREL || !(block.getState(false) instanceof Barrel barrel)) {
            return new TerminalBlockData.Decoded.NotTerminal();
        }
        return read(barrel);
    }

    TerminalBlockData.Decoded read(PersistentDataHolder holder) {
        PersistentDataContainer pdc = holder.getPersistentDataContainer();
        return TerminalBlockData.decode(field -> pdc.get(keys.get(field), PersistentDataType.STRING));
    }

    boolean isTerminal(Block block) {
        return read(block).isTerminal();
    }

    /** Whether an inventory is a placed terminal's stock. */
    boolean isTerminal(Inventory inventory) {
        return inventory.getHolder(false) instanceof Barrel barrel && read(barrel).isTerminal();
    }

    /**
     * Marks a barrel as a terminal and titles its window. Returns false if the block is no longer
     * a barrel.
     */
    boolean write(Block block, TerminalBlockData data) {
        Objects.requireNonNull(data, "data");
        if (!(block.getState() instanceof Barrel barrel)) {
            return false;
        }
        PersistentDataContainer pdc = barrel.getPersistentDataContainer();
        data.encode().forEach((field, value) -> pdc.set(keys.get(field), PersistentDataType.STRING, value));
        barrel.customName(TerminalItems.AUTO_SELL_TERMINAL.appearance().name());
        return barrel.update(true, false);
    }
}
