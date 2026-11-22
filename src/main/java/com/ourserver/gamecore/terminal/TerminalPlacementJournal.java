package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.common.item.CustomItemFactory;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Keeps {@link PendingPlacements} in each player's PDC, which the server saves with the player's
 * inventory, and settles them after a restart (GC-308, MS-85). Main thread only.
 */
final class TerminalPlacementJournal {

    static final String KEY = "pending_terminal_placements";

    private final Server server;
    private final TerminalBlocks blocks;
    private final CustomItemFactory factory;
    private final Logger logger;
    private final NamespacedKey key;

    TerminalPlacementJournal(Plugin plugin, TerminalBlocks blocks, CustomItemFactory factory) {
        Objects.requireNonNull(plugin, "plugin");
        this.server = plugin.getServer();
        this.blocks = Objects.requireNonNull(blocks, "blocks");
        this.factory = Objects.requireNonNull(factory, "factory");
        this.logger = plugin.getLogger();
        this.key = new NamespacedKey(plugin, KEY);
    }

    /** Records a placement in the player's PDC. The caller saves the player. */
    void add(Player player, PendingPlacements.Placement placement) {
        List<PendingPlacements.Placement> placements = read(player);
        placements.add(placement);
        write(player, placements);
    }

    /**
     * Makes the player's in-flight placements durable and clears their records, in the order that
     * keeps a crash recoverable at every step: the player (item gone + records), then each world
     * the placements are in (barrels), then the player again (records cleared).
     *
     * <p>Called on the tick after a placement and when the player quits. Records only live for
     * that one tick, so any record found here belongs to a placement made this session.
     */
    void settle(Player player) {
        List<PendingPlacements.Placement> placements = read(player);
        if (placements.isEmpty()) {
            return;
        }
        player.saveData();
        placements.stream().map(PendingPlacements.Placement::worldId).distinct()
                .map(server::getWorld).filter(Objects::nonNull)
                .forEach(world -> world.save(true));
        write(player, List.of());
        player.saveData();
    }

    /**
     * Settles every placement left in the player's PDC by a crash: refunds the terminal item for
     * each one whose barrel is not in the world, drops the rest, and saves the player so the
     * refund and the cleared records reach the disk together.
     */
    void recover(Player player) {
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        String stored = pdc.get(key, PersistentDataType.STRING);
        if (stored == null) {
            return;
        }
        List<PendingPlacements.Placement> placements = PendingPlacements.decode(stored, entry ->
                logger.severe("Unreadable pending terminal placement for " + player.getName() + " ("
                        + player.getUniqueId() + "): '" + entry + "'. Not refunded; check it by hand."));
        int refunded = 0;
        for (PendingPlacements.Placement placement : placements) {
            if (PendingPlacements.resolve(placement, terminalIdAt(placement)) == PendingPlacements.Resolution.REFUND) {
                give(player, factory.create(TerminalItems.AUTO_SELL_TERMINAL));
                refunded++;
                logger.warning("Auto-Sell Terminal " + placement.terminalId() + " placed by " + player.getName()
                        + " at " + describe(placement) + " was not saved before the server stopped; item returned");
            }
        }
        pdc.remove(key);
        player.saveData();
        if (refunded > 0) {
            player.sendMessage(net.kyori.adventure.text.Component.text(
                    "The server stopped before your Auto-Sell Terminal was saved. It has been returned to you ("
                            + refunded + ").", net.kyori.adventure.text.format.NamedTextColor.YELLOW));
        }
    }

    private UUID terminalIdAt(PendingPlacements.Placement placement) {
        World world = server.getWorld(placement.worldId());
        if (world == null) {
            return null;
        }
        // Loads the chunk if needed; this runs once per crash-interrupted placement.
        return blocks.read(world.getBlockAt(placement.x(), placement.y(), placement.z()))
                instanceof TerminalBlockData.Decoded.Terminal terminal ? terminal.data().terminalId() : null;
    }

    private static void give(Player player, ItemStack item) {
        player.getInventory().addItem(item).values()
                .forEach(left -> player.getWorld().dropItemNaturally(player.getLocation(), left));
    }

    private List<PendingPlacements.Placement> read(Player player) {
        String stored = player.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        return new ArrayList<>(PendingPlacements.decode(stored, entry ->
                logger.severe("Unreadable pending terminal placement for " + player.getName() + ": '" + entry + "'")));
    }

    private void write(Player player, List<PendingPlacements.Placement> placements) {
        String encoded = PendingPlacements.encode(placements);
        if (encoded == null) {
            player.getPersistentDataContainer().remove(key);
        } else {
            player.getPersistentDataContainer().set(key, PersistentDataType.STRING, encoded);
        }
    }

    private static String describe(PendingPlacements.Placement p) {
        return p.worldId() + " " + p.x() + "," + p.y() + "," + p.z();
    }
}
