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

    private static final List<String> STATUS_FIELDS = List.of(TerminalStatus.PAUSED, TerminalStatus.LAST_SALE_MINOR,
            TerminalStatus.LAST_SALE_AT);

    private final Map<String, NamespacedKey> keys = new HashMap<>();
    private final NamespacedKey claimKey;
    private final NamespacedKey modelFrontKey;

    final NamespacedKey reservationKey;

    TerminalBlocks(Plugin plugin) {
        reservationKey = new NamespacedKey(plugin, "reserved_sale");
        Objects.requireNonNull(plugin, "plugin");
        FIELDS.forEach(field -> keys.put(field, new NamespacedKey(plugin, field)));
        STATUS_FIELDS.forEach(field -> keys.put(field, new NamespacedKey(plugin, field)));
        claimKey = new NamespacedKey(plugin, TerminalClaimBinding.FIELD);
        modelFrontKey = new NamespacedKey(plugin, MODEL_FRONT);
    }

    /** Which way the terminal's model faces ({@link TerminalModel}); not part of its registration. */
    static final String MODEL_FRONT = "model_front";

    /** The stored model front, empty for a terminal placed before the model existed. */
    java.util.Optional<String> readModelFront(PersistentDataHolder holder) {
        return java.util.Optional.ofNullable(holder.getPersistentDataContainer().get(modelFrontKey, PersistentDataType.STRING));
    }

    /** Stores the model front on a fresh copy of the block entity. False if it is no longer a barrel. */
    boolean writeModelFront(Block block, org.bukkit.block.BlockFace front) {
        Objects.requireNonNull(front, "front");
        if (!(block.getState() instanceof Barrel barrel)) {
            return false;
        }
        barrel.getPersistentDataContainer().set(modelFrontKey, PersistentDataType.STRING, front.name());
        return barrel.update(true, false);
    }

    boolean reserved(Inventory inventory) {
        return inventory.getHolder(false) instanceof Barrel barrel && barrel.getPersistentDataContainer().has(reservationKey);
    }

    /** Which claim a terminal belongs to; empty for a terminal placed before bindings were stored. */
    java.util.Optional<TerminalClaimBinding> readClaim(PersistentDataHolder holder) {
        return TerminalClaimBinding.decode(holder.getPersistentDataContainer().get(claimKey, PersistentDataType.STRING));
    }

    /** Stores a terminal's claim binding on a fresh copy of the block entity. False if it is no longer a barrel. */
    boolean writeClaim(Block block, TerminalClaimBinding binding) {
        Objects.requireNonNull(binding, "binding");
        if (!(block.getState() instanceof Barrel barrel)) {
            return false;
        }
        barrel.getPersistentDataContainer().set(claimKey, PersistentDataType.STRING, binding.encode());
        return barrel.update(true, false);
    }

    /** A terminal's paused flag and last sale; {@link TerminalStatus#NEW} when none is stored. */
    TerminalStatus readStatus(PersistentDataHolder holder) {
        PersistentDataContainer pdc = holder.getPersistentDataContainer();
        return TerminalStatus.decode(field -> pdc.get(keys.get(field), PersistentDataType.STRING));
    }

    /**
     * Stores a terminal's status, the same way {@link #write} stores its registration: on a fresh copy
     * of the block entity that is then written back. Returns false if the block is no longer a barrel.
     */
    boolean writeStatus(Block block, TerminalStatus status) {
        Objects.requireNonNull(status, "status");
        if (!(block.getState() instanceof Barrel barrel)) {
            return false;
        }
        storeStatus(barrel, status);
        return barrel.update(true, false);
    }

    void storeStatus(Barrel barrel, TerminalStatus status) {
        PersistentDataContainer pdc = barrel.getPersistentDataContainer();
        status.encode().forEach((field, value) -> {
            if (value == null) {
                pdc.remove(keys.get(field));
            } else {
                pdc.set(keys.get(field), PersistentDataType.STRING, value);
            }
        });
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
