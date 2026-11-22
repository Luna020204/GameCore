package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.identity.permission.PermissionContext;
import com.ourserver.gamecore.identity.permission.PermissionDecision;
import com.ourserver.gamecore.identity.permission.PermissionService;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Animals;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.InventoryHolder;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Protects active claims (GC-103, GDD 2.2): without a role, a player cannot break or place blocks,
 * use buckets, open containers or use doors and switches in someone else's claim. Every player check
 * (including protected entity actions) goes through the GC-003 permission service with {@link ClaimPolicies}; only an explicit allow lets
 * the action through.
 *
 * <p>Things no player does directly are stopped at the claim's edge:
 * <ul>
 *   <li>a piston moving blocks into, out of or inside a claim it is not itself in,</li>
 *   <li>explosions (claimed blocks are taken off the list, the rest still explode),</li>
 *   <li>a hopper or hopper minecart outside a claim taking items out of a container inside it,</li>
 *   <li>water and lava flowing in from outside, and fire spreading, burning or igniting inside.</li>
 * </ul>
 * PvP is allowed everywhere (GDD 2.2). Expired claims protect nothing.
 */
public final class ClaimProtectionListener implements Listener {

    private static final long MESSAGE_COOLDOWN_MILLIS = 2_000;

    private final ClaimIndex index;
    private final PermissionService permissions;
    private final Map<UUID, Long> lastMessage = new ConcurrentHashMap<>();

    public ClaimProtectionListener(ClaimIndex index, PermissionService permissions) {
        this.index = Objects.requireNonNull(index, "index");
        this.permissions = Objects.requireNonNull(permissions, "permissions");
    }

    // --- players ---

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBreak(BlockBreakEvent event) {
        if (!allowed(event.getPlayer(), event.getBlock(), ClaimAction.BUILD)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent event) {
        if (!allowed(event.getPlayer(), event.getBlockPlaced(), ClaimAction.BUILD)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBucketEmpty(PlayerBucketEmptyEvent event) {
        if (!allowed(event.getPlayer(), event.getBlock(), ClaimAction.BUILD)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBucketFill(PlayerBucketFillEvent event) {
        if (!allowed(event.getPlayer(), event.getBlock(), ClaimAction.BUILD)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    void onInteract(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (block == null || event.useInteractedBlock() == Event.Result.DENY) {
            return;
        }
        ClaimAction action = interaction(event.getAction(), block);
        if (action != null && !allowed(event.getPlayer(), block, action)) {
            event.setUseInteractedBlock(Event.Result.DENY);
            if (event.getAction() == Action.PHYSICAL) {
                event.setCancelled(true); // pressure plates and farmland
            }
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onEntityDamage(EntityDamageByEntityEvent event) {
        if (!isProtectedEntity(event.getEntity())) {
            return;
        }
        Entity attacker = event.getDamageSource().getCausingEntity();
        Player player = attackingPlayer(attacker != null ? attacker : event.getDamager());
        if (player != null && !allowed(player, event.getEntity().getLocation(), ClaimAction.BUILD)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onHangingBreak(HangingBreakByEntityEvent event) {
        Player player = attackingPlayer(event.getRemover());
        if (player != null && !allowed(player, event.getEntity().getLocation(), ClaimAction.BUILD)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onHangingPlace(HangingPlaceEvent event) {
        Player player = event.getPlayer();
        if (player != null && (!allowed(player, event.getEntity().getLocation(), ClaimAction.BUILD)
                || !allowed(player, event.getBlock(), ClaimAction.BUILD))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onEntityPlace(EntityPlaceEvent event) {
        Player player = event.getPlayer();
        if (player != null && event.getEntity() instanceof ArmorStand
                && !allowed(player, event.getEntity().getLocation(), ClaimAction.BUILD)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onEntityInteract(PlayerInteractEntityEvent event) {
        protectInteraction(event);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onEntityInteractAt(PlayerInteractAtEntityEvent event) {
        protectInteraction(event);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        protectInteraction(event);
    }

    private void protectInteraction(PlayerInteractEntityEvent event) {
        Entity target = event.getRightClicked();
        if (isProtectedEntity(target) && !allowed(event.getPlayer(), target.getLocation(), ClaimAction.BUILD)) {
            event.setCancelled(true);
        }
    }

    private static boolean isProtectedEntity(Entity entity) {
        return entity instanceof Hanging || entity instanceof ArmorStand || entity instanceof Animals;
    }

    private static Player attackingPlayer(Entity entity) {
        if (entity instanceof Player player) {
            return player;
        }
        if (entity instanceof Projectile projectile && projectile.getShooter() instanceof Player player) {
            return player;
        }
        return null;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onIgnite(BlockIgniteEvent event) {
        Player player = event.getPlayer();
        if (player != null) {
            if (!allowed(player, event.getBlock(), ClaimAction.BUILD)) {
                event.setCancelled(true);
            }
        } else if (claimAt(event.getBlock()).isPresent()) {
            event.setCancelled(true); // spread, lava, lightning
        }
    }

    // --- no player ---

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPistonExtend(BlockPistonExtendEvent event) {
        if (pistonCrossesClaims(event.getBlock(), event.getBlocks(), event.getDirection())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPistonRetract(BlockPistonRetractEvent event) {
        if (pistonCrossesClaims(event.getBlock(), event.getBlocks(), event.getDirection())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(block -> claimAt(block).isPresent());
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(block -> claimAt(block).isPresent());
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onFlow(BlockFromToEvent event) {
        if (!sameZone(zone(event.getBlock()), zone(event.getToBlock())) && zone(event.getToBlock()) != null) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onSpread(BlockSpreadEvent event) {
        if (event.getSource().getType() == Material.FIRE && claimAt(event.getBlock()).isPresent()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBurn(BlockBurnEvent event) {
        if (claimAt(event.getBlock()).isPresent()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onItemMove(InventoryMoveItemEvent event) {
        Location from = event.getSource().getLocation();
        Location to = event.getDestination().getLocation();
        if (from == null || to == null) {
            return;
        }
        UUID source = zone(from);
        if (source != null && !sameZone(source, zone(to))) {
            event.setCancelled(true); // taking out of a claim from outside it
        }
    }

    // --- decisions ---

    /** What clicking a block asks for: opening it, using it, or nothing protected. */
    static ClaimAction interaction(Action action, Block block) {
        if (action == Action.PHYSICAL) {
            return ClaimAction.USE_BLOCK;
        }
        if (action != Action.RIGHT_CLICK_BLOCK) {
            return null;
        }
        if (block.getState(false) instanceof InventoryHolder) {
            return ClaimAction.OPEN_CONTAINER;
        }
        return isUsable(block.getType()) ? ClaimAction.USE_BLOCK : null;
    }

    // Blocks that do something when right-clicked without being a container. An explicit list,
    // because Material.isInteractable() is deprecated as incomplete.
    private static boolean isUsable(Material type) {
        return Tag.DOORS.isTagged(type) || Tag.TRAPDOORS.isTagged(type) || Tag.FENCE_GATES.isTagged(type)
                || Tag.BUTTONS.isTagged(type) || Tag.BEDS.isTagged(type) || Tag.ANVIL.isTagged(type)
                || Tag.CANDLE_CAKES.isTagged(type) || USABLE.contains(type);
    }

    private static final java.util.Set<Material> USABLE = java.util.EnumSet.of(Material.LEVER, Material.REPEATER,
            Material.COMPARATOR, Material.NOTE_BLOCK, Material.DAYLIGHT_DETECTOR, Material.BELL, Material.CAKE,
            Material.RESPAWN_ANCHOR, Material.JUKEBOX, Material.LECTERN, Material.CAULDRON, Material.WATER_CAULDRON,
            Material.LAVA_CAULDRON, Material.POWDER_SNOW_CAULDRON, Material.COMPOSTER, Material.BEACON,
            Material.FLOWER_POT, Material.CHISELED_BOOKSHELF, Material.DECORATED_POT, Material.VAULT, Material.CRAFTER);

    private boolean allowed(Player player, Block block, ClaimAction action) {
        return allowed(player, block.getWorld().getUID(), block.getX(), block.getZ(), action);
    }

    private boolean allowed(Player player, Location location, ClaimAction action) {
        return allowed(player, location.getWorld().getUID(), location.getBlockX(), location.getBlockZ(), action);
    }

    private boolean allowed(Player player, UUID worldId, int x, int z, ClaimAction action) {
        long now = System.currentTimeMillis();
        Optional<ActiveClaim> claim = index.at(worldId, x, z, now);
        if (claim.isEmpty()) {
            return true;
        }
        PermissionDecision decision = permissions.check(action,
                new PermissionContext(player.getUniqueId(), new ClaimPolicies.Target(claim.get(), now)));
        if (ClaimPolicies.allowed(decision)) {
            return true;
        }
        Long last = lastMessage.get(player.getUniqueId());
        if (decision instanceof PermissionDecision.Deny deny && (last == null || now - last >= MESSAGE_COOLDOWN_MILLIS)) {
            lastMessage.put(player.getUniqueId(), now);
            player.sendMessage(deny.message());
        }
        return false;
    }

    private boolean pistonCrossesClaims(Block piston, List<Block> moved, BlockFace direction) {
        UUID pistonZone = zone(piston);
        for (Block block : moved) {
            UUID from = zone(block);
            UUID to = zone(block.getRelative(direction));
            if ((from != null && !sameZone(from, pistonZone)) || (to != null && !sameZone(to, pistonZone))) {
                return true;
            }
        }
        // The piston head itself moves into the next block.
        UUID head = zone(piston.getRelative(direction));
        return head != null && !sameZone(head, pistonZone);
    }

    private Optional<ActiveClaim> claimAt(Block block) {
        return index.at(block.getWorld().getUID(), block.getX(), block.getZ(), System.currentTimeMillis());
    }

    // The ID of the active claim over a block, or null for unclaimed land.
    private UUID zone(Block block) {
        return claimAt(block).map(active -> active.claim().claimId()).orElse(null);
    }

    private UUID zone(Location location) {
        if (location.getWorld() == null) {
            return null;
        }
        return index.at(location.getWorld().getUID(), location.getBlockX(), location.getBlockZ(), System.currentTimeMillis())
                .map(active -> active.claim().claimId()).orElse(null);
    }

    static boolean sameZone(UUID a, UUID b) {
        return Objects.equals(a, b);
    }
}
