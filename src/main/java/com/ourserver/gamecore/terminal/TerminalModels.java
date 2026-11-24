package com.ourserver.gamecore.terminal;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.CustomModelData;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Draws {@link TerminalModel} over every placed terminal in a loaded chunk (Paper side of
 * {@link TerminalModelRegistry}). Main thread.
 *
 * <ul>
 *   <li>The displays are not saved with the world ({@code setPersistent(false)}): after a restart
 *       or when a chunk loads they are made again from the terminals themselves, so they cannot pile
 *       up, and a terminal's data never depends on them.</li>
 *   <li>Placing shows the model one tick later, after the terminal is marked; breaking removes it.</li>
 *   <li>Every {@link #CHECK_TICKS} the shown models are checked: cheap, only the terminals already
 *       found, no chunk scan.</li>
 *   <li>Each terminal has two displays: the body, lit like its surroundings, and the neon layer (the SELL
 *       letters and the LED) at full brightness. The neon layer is hidden by default and shown only to
 *       players with the resource pack loaded; without it they would see a fully lit plain barrel.</li>
 *   <li>The neon screen follows the terminal ({@link TerminalNeon}): re-read after hopper or player
 *       inventory changes (batched), owner joins and quits, the minute check, and SOLD! after a paid sale.
 *       Only the neon display's item changes; nothing is spawned for it.</li>
 *   <li>Nothing here changes stock, sales, owners or claims, and the database is never read.</li>
 * </ul>
 */
final class TerminalModels implements Listener {

    /** How often the shown models are checked: lost displays, removed terminals, light. */
    static final long CHECK_TICKS = 20L * 60;

    private final Plugin plugin;
    private final TerminalBlocks blocks;
    private final TerminalNeonStatus status;
    private final TerminalModelRegistry registry;
    private final Set<Chunk> pendingChunks = new LinkedHashSet<>();
    // Main thread. Every live neon display, to show to players who load the pack later.
    private final Set<ItemDisplay> neon = new HashSet<>();
    private boolean chunkTaskQueued;
    private BukkitTask checks;

    TerminalModels(Plugin plugin, TerminalBlocks blocks, TerminalNeonStatus status) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
        this.status = Objects.requireNonNull(status, "status");
        this.registry = new TerminalModelRegistry(new PaperSite(), (ticks, task) -> {
            BukkitTask scheduled = plugin.getServer().getScheduler().runTaskLater(plugin, task, ticks);
            return scheduled::cancel;
        });
    }

    /**
     * The sell cycle paid a sale at {@code place} and saved the barrel without the sold stock: SOLD! for two
     * seconds. Called on the main thread; a problem here never reaches the sale.
     */
    void sold(Location place) {
        try {
            registry.sold(pos(place.getBlock()));
        } catch (RuntimeException e) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "Could not show SOLD! at " + place, e);
        }
    }

    // A hopper filling a terminal, or a player changing its slots: re-read its screen shortly.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onMoveItem(InventoryMoveItemEvent event) {
        changed(event.getDestination());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onClick(InventoryClickEvent event) {
        changed(event.getView().getTopInventory());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDrag(InventoryDragEvent event) {
        changed(event.getView().getTopInventory());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onClose(InventoryCloseEvent event) {
        changed(event.getView().getTopInventory());
    }

    // A terminal sells only while its owner is online.
    @EventHandler(priority = EventPriority.MONITOR)
    void onQuit(PlayerQuitEvent event) {
        registry.changedAll();
    }

    private void changed(Inventory inventory) {
        if (inventory.getHolder(false) instanceof Barrel barrel) {
            registry.changed(pos(barrel.getBlock()));
        }
    }

    /** Registers the listener, removes leftovers, shows every loaded terminal and starts the checks. */
    void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        for (World world : plugin.getServer().getWorlds()) {
            removeLeftovers(world.getEntitiesByClass(ItemDisplay.class));
            for (Chunk chunk : world.getLoadedChunks()) {
                registry.showAll(terminalsIn(chunk));
            }
        }
        checks = plugin.getServer().getScheduler().runTaskTimer(plugin, registry::validate, CHECK_TICKS, CHECK_TICKS);
    }

    /** Stops the checks and removes every model. Safe to call more than once. */
    void stop() {
        if (checks != null) {
            checks.cancel();
            checks = null;
        }
        pendingChunks.clear();
        registry.clear();
        neon.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onJoin(PlayerJoinEvent event) {
        // The server pack is answered while joining, before this event, so the status is already known.
        if (seesNeon(event.getPlayer())) {
            showNeon(event.getPlayer());
        }
        registry.changedAll();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onPackStatus(PlayerResourcePackStatusEvent event) {
        switch (TerminalModel.neonAnswer(serverPack(), event.getID(), event.getStatus())) {
            case SHOW -> showNeon(event.getPlayer());
            case HIDE -> {
                for (ItemDisplay display : neon) {
                    event.getPlayer().hideEntity(plugin, display);
                }
            }
            case IGNORE -> { }
        }
    }

    private java.util.Optional<java.util.UUID> serverPack() {
        return java.util.Optional.ofNullable(plugin.getServer().getServerResourcePack())
                .map(org.bukkit.packs.ResourcePack::getId);
    }

    private boolean seesNeon(Player player) {
        try {
            return TerminalModel.seesNeonOnJoin(serverPack(), player.getResourcePackStatus());
        } catch (UnsupportedOperationException e) {
            return false;
        }
    }

    private void showNeon(Player player) {
        for (ItemDisplay display : neon) {
            if (display.isValid()) {
                player.showEntity(plugin, display);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent event) {
        if (event.getBlockPlaced().getType() != Material.BARREL) {
            return;
        }
        Block block = event.getBlockPlaced();
        BlockFace front = TerminalModel.placedFront(event.getPlayer().getFacing());
        // TerminalBlockListener marks the barrel during the event and checks the mark on the next tick;
        // this runs after that check, so only a real terminal gets a front and a model.
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!blocks.read(block).isTerminal()) {
                return;
            }
            if (block.getState(false) instanceof Barrel barrel && blocks.readModelFront(barrel).isEmpty()) {
                blocks.writeModelFront(block, front);
            }
            registry.show(pos(block));
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent event) {
        registry.hide(pos(event.getBlock()));
    }

    // Entities are better not added while a chunk is still loading, so the chunk is handled next tick.
    @EventHandler(priority = EventPriority.MONITOR)
    void onChunkLoad(ChunkLoadEvent event) {
        pendingChunks.add(event.getChunk());
        if (!chunkTaskQueued) {
            chunkTaskQueued = true;
            plugin.getServer().getScheduler().runTask(plugin, this::showPendingChunks);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onChunkUnload(ChunkUnloadEvent event) {
        Chunk chunk = event.getChunk();
        pendingChunks.remove(chunk);
        registry.chunkUnloaded(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ());
    }

    private void showPendingChunks() {
        chunkTaskQueued = false;
        List<Chunk> chunks = new ArrayList<>(pendingChunks);
        pendingChunks.clear();
        for (Chunk chunk : chunks) {
            if (chunk.isLoaded()) {
                registry.showAll(terminalsIn(chunk));
            }
        }
    }

    private List<TerminalModelRegistry.Pos> terminalsIn(Chunk chunk) {
        List<TerminalModelRegistry.Pos> found = new ArrayList<>();
        for (BlockState state : chunk.getTileEntities(block -> block.getType() == Material.BARREL, false)) {
            if (state instanceof Barrel barrel && blocks.read(barrel).isTerminal()) {
                found.add(pos(state.getBlock()));
            }
        }
        return found;
    }

    // A display of ours that is still in the world from before (a plugin reload) is never tracked.
    private void removeLeftovers(Iterable<? extends Entity> entities) {
        for (Entity entity : entities) {
            if (entity.getScoreboardTags().contains(TerminalModel.TAG)) {
                entity.remove();
            }
        }
    }

    private static TerminalModelRegistry.Pos pos(Block block) {
        return new TerminalModelRegistry.Pos(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }

    /** The barrel item the pack draws as {@code key}: the machine's body or its neon layer. */
    static ItemStack modelItem(String key) {
        ItemStack item = ItemStack.of(Material.BARREL);
        item.setData(DataComponentTypes.CUSTOM_MODEL_DATA, CustomModelData.customModelData().addString(key).build());
        return item;
    }

    private final class PaperSite implements TerminalModelRegistry.Site {

        private Block block(TerminalModelRegistry.Pos pos) {
            World world = plugin.getServer().getWorld(pos.world());
            return world == null ? null : world.getBlockAt(pos.x(), pos.y(), pos.z());
        }

        @Override
        public boolean isLoaded(TerminalModelRegistry.Pos pos) {
            World world = plugin.getServer().getWorld(pos.world());
            return world != null && world.isChunkLoaded(pos.chunkX(), pos.chunkZ());
        }

        @Override
        public boolean isTerminal(TerminalModelRegistry.Pos pos) {
            Block block = block(pos);
            return block != null && blocks.read(block).isTerminal();
        }

        @Override
        public BlockFace front(TerminalModelRegistry.Pos pos) {
            Block block = block(pos);
            BlockFace facing = block.getBlockData() instanceof Directional directional ? directional.getFacing() : BlockFace.UP;
            return TerminalModel.front(block.getState(false) instanceof Barrel barrel ? blocks.readModelFront(barrel)
                    : java.util.Optional.empty(), facing);
        }

        @Override
        public TerminalModel.Light light(TerminalModelRegistry.Pos pos, BlockFace front) {
            Block block = block(pos);
            List<TerminalModel.Neighbour> neighbours = new ArrayList<>();
            for (BlockFace side : TerminalModel.lightSides(front)) {
                Block next = block.getRelative(side);
                if (next.getWorld().isChunkLoaded(next.getX() >> 4, next.getZ() >> 4)) {
                    neighbours.add(new TerminalModel.Neighbour(next.getType().isOccluding(), next.getLightFromBlocks(),
                            next.getLightFromSky()));
                }
            }
            return TerminalModel.light(neighbours);
        }

        @Override
        public TerminalNeon.Status status(TerminalModelRegistry.Pos pos) {
            Block block = block(pos);
            return block != null && block.getState(false) instanceof Barrel barrel ? status.read(barrel) : TerminalNeon.Status.EMPTY;
        }

        @Override
        public TerminalModelRegistry.Model spawn(TerminalModelRegistry.Pos pos, BlockFace front, TerminalModel.Light light,
                                                 TerminalNeon.Display screen) {
            Block block = block(pos);
            Location centre = block.getLocation().add(0.5, 0.5, 0.5);
            centre.setYaw(0);
            centre.setPitch(0);
            ItemDisplay display = spawnLayer(block, centre, TerminalModel.MODEL_KEY, front, light, true);
            ItemDisplay glow = spawnLayer(block, centre, screen.modelKey(), front, TerminalModel.NEON_LIGHT, false);
            neon.add(glow);
            for (Player player : plugin.getServer().getOnlinePlayers()) {
                if (seesNeon(player)) {
                    player.showEntity(plugin, glow);
                }
            }
            return new TerminalModelRegistry.Model() {
                @Override
                public boolean isValid() {
                    return display.isValid() && glow.isValid();
                }

                @Override
                public void light(TerminalModel.Light next) {
                    display.setBrightness(new Display.Brightness(next.block(), next.sky()));
                }

                @Override
                public void neon(TerminalNeon.Display next) {
                    glow.setItemStack(modelItem(next.modelKey()));
                }

                @Override
                public void remove() {
                    display.remove();
                    glow.remove();
                    neon.remove(glow);
                }
            };
        }

        // One display of the model; the neon layer starts hidden and is shown per player.
        private ItemDisplay spawnLayer(Block block, Location centre, String key, BlockFace front, TerminalModel.Light light,
                                       boolean visibleToAll) {
            return block.getWorld().spawn(centre, ItemDisplay.class, entity -> {
                entity.setPersistent(false);
                entity.setVisibleByDefault(visibleToAll);
                entity.addScoreboardTag(TerminalModel.TAG);
                entity.setItemStack(modelItem(key));
                entity.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                entity.setTransformation(TerminalModel.transformation(front));
                entity.setBrightness(new Display.Brightness(light.block(), light.sky()));
                entity.setShadowRadius(0);
                entity.setInvulnerable(true);
            });
        }
    }
}