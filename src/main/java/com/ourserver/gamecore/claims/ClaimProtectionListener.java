package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.identity.permission.PermissionContext;
import com.ourserver.gamecore.identity.permission.PermissionDecision;
import com.ourserver.gamecore.identity.permission.PermissionService;
import io.papermc.paper.event.block.PlayerShearBlockEvent;
import io.papermc.paper.event.player.PlayerOpenSignEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Animals;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Ravager;
import org.bukkit.entity.Silverfish;
import org.bukkit.entity.Wither;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityBreakDoorEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.world.StructureGrowEvent;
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
import java.util.function.Predicate;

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
 *   <li>water and lava flowing in from outside, and fire spreading, burning or igniting inside,</li>
 *   <li>a dispenser placing or taking blocks and fluids in a claim it is not itself in (P0-C1),</li>
 *   <li>bone meal and growing trees spreading into another claim (P0-C1),</li>
 *   <li>withers, endermen, ravagers and silverfish changing claimed blocks, and mobs breaking
 *       claimed doors (P0-C3). Villagers, animals and falling blocks are left to vanilla.</li>
 * </ul>
 * Signs (P0-C2): editing, dyeing, glowing or waxing a sign needs {@link ClaimAction#BUILD}; a waxed
 * sign cannot be changed by anyone, so clicking one (and running its click commands) stays open to all.
 *
 * <p>Tools (P0-C4) need {@link ClaimAction#BUILD}: stripping, scraping and unwaxing with an axe,
 * paths with a shovel, tilling with a hoe, waxing copper, brushing, water bottles on dirt, shearing
 * pumpkins, beehives and weeping or twisting vine and kelp tips, bottling honey, spawn eggs on
 * spawners and moving a dragon egg. Picking sweet or glow berries needs {@link ClaimAction#USE_BLOCK}
 * (members may). Opening chests, using doors and clicking command signs are not changed: the checks
 * are on the block change, not on the click. Farmland trampling is stopped server-wide, not here.
 * PvP is allowed everywhere (GDD 2.2). Expired claims protect nothing.
 */
public final class ClaimProtectionListener implements Listener {

    private static final long MESSAGE_COOLDOWN_MILLIS = 2_000;

    private final ClaimIndex index;
    private final PermissionService permissions;
    private final Predicate<Material> usableByTag;
    private final Map<UUID, Long> lastMessage = new ConcurrentHashMap<>();

    public ClaimProtectionListener(ClaimIndex index, PermissionService permissions) {
        this(index, permissions, ClaimProtectionListener::usableByTag);
    }

    /**
     * @param usableByTag the doors, trapdoors, gates, buttons, beds, anvils and candle cakes. On the
     *                    server these are Bukkit's block tags ({@link #usableByTag}); tests, which have
     *                    no server to read tags from, pass the same blocks by name.
     */
    ClaimProtectionListener(ClaimIndex index, PermissionService permissions, Predicate<Material> usableByTag) {
        this.index = Objects.requireNonNull(index, "index");
        this.permissions = Objects.requireNonNull(permissions, "permissions");
        this.usableByTag = Objects.requireNonNull(usableByTag, "usableByTag");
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
        ClaimAction action = interaction(event.getAction(), block, usableByTag);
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

    // --- signs (P0-C2) ---

    // Backstops for the right-click check in onInteract: the editor opening, and the new text itself.
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onSignOpen(PlayerOpenSignEvent event) {
        if (event.getCause() != PlayerOpenSignEvent.Cause.PLUGIN
                && !allowed(event.getPlayer(), event.getSign().getBlock(), ClaimAction.BUILD)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onSignChange(SignChangeEvent event) {
        if (!allowed(event.getPlayer(), event.getBlock(), ClaimAction.BUILD)) {
            event.setCancelled(true);
        }
    }

    // --- no player ---

    /**
     * P0-C1: a dispenser changes only the block in front of it (buckets, shulker boxes, pumpkins,
     * skulls, powder snow, flint and steel, shears, honeycomb). It may not reach into a claim it is
     * not in. Droppers only move items and are left alone; so are dispensers facing out of their own
     * claim, inside it, or in unclaimed land.
     */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onDispense(BlockDispenseEvent event) {
        Block dispenser = event.getBlock();
        if (dispenser.getType() != Material.DISPENSER || !(dispenser.getBlockData() instanceof Directional directional)) {
            return;
        }
        UUID target = zone(dispenser.getRelative(directional.getFacing()));
        if (target != null && !sameZone(zone(dispenser), target)) {
            event.setCancelled(true);
        }
    }

    /**
     * P0-C1: bone meal changes more than the block it hits (grass, flowers, seagrass, a tree). A
     * player keeps only the blocks they may build on; without a player (a dispenser), only the
     * blocks in the same claim as the fertilized block, or unclaimed land, change.
     */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onFertilize(BlockFertilizeEvent event) {
        Player player = event.getPlayer();
        if (player != null && !allowed(player, event.getBlock(), ClaimAction.BUILD)) {
            event.setCancelled(true);
            return;
        }
        keepReachable(event.getBlocks(), player, zone(event.getBlock()));
    }

    /** P0-C1: a tree or huge mushroom growing next to a claim does not grow into it. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onGrow(StructureGrowEvent event) {
        Player player = event.getPlayer();
        if (player != null && !allowed(player, event.getLocation(), ClaimAction.BUILD)) {
            event.setCancelled(true);
            return;
        }
        keepReachable(event.getBlocks(), player, zone(event.getLocation()));
    }

    private void keepReachable(List<BlockState> changes, Player player, UUID origin) {
        changes.removeIf(state -> {
            UUID target = zone(state.getBlock());
            if (target == null || sameZone(origin, target)) {
                return false;
            }
            return player == null || !permitted(player, state.getWorld().getUID(), state.getX(), state.getZ(), ClaimAction.BUILD);
        });
    }

    /**
     * P0-C3: mobs that grief do not change claimed blocks. Withers breaking blocks when hurt, endermen
     * taking or leaving blocks, ravagers breaking leaves and crops, silverfish entering or leaving
     * stone, and any mob breaking a door ({@link EntityBreakDoorEvent} is an
     * {@link EntityChangeBlockEvent}). Villagers farming, sheep, bees, foxes, rabbits, turtles,
     * falling blocks and lightning keep their vanilla behaviour. Wither skulls and the wither's
     * spawn blast are explosions, already handled by {@link #onEntityExplode}.
     */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onEntityChangeBlock(EntityChangeBlockEvent event) {
        // P0-C4: a player, or a player's arrow or thrown potion, changing a block. In Paper 26.3 the
        // tool block transformers (axe strip, scrape and wax off, shovel path, hoe till) and honeycomb
        // waxing, water bottles on dirt, brushing, glow berry picking and lighting TNT all call this
        // with the player before the block changes.
        // Farmland trampling is cancelled server-wide before this runs (world.FarmlandTrampleListener).
        Player player = attackingPlayer(event.getEntity());
        if (player != null) {
            if (!allowed(player, event.getBlock(), changeAction(event.getBlock().getType()))) {
                event.setCancelled(true);
            }
            return;
        }
        if (griefs(event) && claimAt(event.getBlock()).isPresent()) {
            event.setCancelled(true);
        }
    }

    /** P0-C4: shears on a pumpkin (carving) or a beehive (taking honeycomb) change the block. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onShearBlock(PlayerShearBlockEvent event) {
        if (!allowed(event.getPlayer(), event.getBlock(), ClaimAction.BUILD)) {
            event.setCancelled(true);
        }
    }

    /** P0-C4: picking sweet berries or glow berries is using the farm: members may, visitors may not. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onHarvest(PlayerHarvestBlockEvent event) {
        if (!allowed(event.getPlayer(), event.getHarvestedBlock(), ClaimAction.USE_BLOCK)) {
            event.setCancelled(true);
        }
    }

    /** What a player's own block change needs: picking berries is using, every other change building. */
    static ClaimAction changeAction(Material block) {
        return HARVESTABLE.contains(block) ? ClaimAction.USE_BLOCK : ClaimAction.BUILD;
    }

    private static final java.util.Set<Material> HARVESTABLE = java.util.EnumSet.of(Material.SWEET_BERRY_BUSH,
            Material.CAVE_VINES, Material.CAVE_VINES_PLANT);

    static boolean griefs(EntityChangeBlockEvent event) {
        Entity entity = event.getEntity();
        return event instanceof EntityBreakDoorEvent || entity instanceof Wither || entity instanceof Enderman
                || entity instanceof Ravager || entity instanceof Silverfish;
    }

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
        UUID from = zone(event.getBlock());
        UUID to = zone(event.getToBlock());
        if (!sameZone(from, to) && (to != null || leavesItsClaim(event.getBlock().getType(), from))) {
            event.setCancelled(true);
        }
    }

    // P0-C4: a dragon egg teleports (left or right click) through BlockFromToEvent; it may not jump
    // out of the claim it is in. Water and lava may still flow out of a claim.
    static boolean leavesItsClaim(Material type, UUID from) {
        return type == Material.DRAGON_EGG && from != null;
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
    static ClaimAction interaction(Action action, Block block, Predicate<Material> usableByTag) {
        if (action == Action.PHYSICAL) {
            return ClaimAction.USE_BLOCK;
        }
        if (action != Action.RIGHT_CLICK_BLOCK) {
            return null;
        }
        BlockState state = block.getState(false);
        if (state instanceof Sign sign) {
            return signAction(sign.isWaxed());
        }
        if (state instanceof InventoryHolder) {
            return ClaimAction.OPEN_CONTAINER;
        }
        ClaimAction stateChange = stateChange(block.getType());
        if (stateChange != null) {
            return stateChange;
        }
        Material type = block.getType();
        return usableByTag.test(type) || USABLE.contains(type) ? ClaimAction.USE_BLOCK : null;
    }

    /**
     * P0-C4: right-clicks that change a block without an event of their own in Paper 26.3. A glass
     * bottle on a beehive takes honey, a spawn egg on a spawner changes its mob, a dragon egg
     * teleports, shears on a weeping or twisting vine or kelp tip stop its growth: building.
     * Picking berries (sweet berry bushes, glow berry vines, whose tips shears also stop), redstone
     * dust (dot or cross), candles (put out) and campfires (food put on) work like a lever: using.
     */
    static ClaimAction stateChange(Material type) {
        if (BUILD_ON_CLICK.contains(type)) {
            return ClaimAction.BUILD;
        }
        if (HARVESTABLE.contains(type) || type == Material.REDSTONE_WIRE || type == Material.CAMPFIRE
                || type == Material.SOUL_CAMPFIRE || type.name().endsWith("CANDLE")) {
            return ClaimAction.USE_BLOCK;
        }
        return null;
    }

    private static final java.util.Set<Material> BUILD_ON_CLICK = java.util.EnumSet.of(Material.BEEHIVE,
            Material.BEE_NEST, Material.SPAWNER, Material.TRIAL_SPAWNER, Material.DRAGON_EGG,
            Material.WEEPING_VINES, Material.TWISTING_VINES, Material.KELP);

    /**
     * P0-C2: right-clicking an unwaxed sign opens its editor, or dyes, glows or waxes it with the item
     * in hand: that is building. A waxed sign cannot be changed any more (vanilla ignores dye and wax
     * on it), and clicking it only runs its click commands, so it is open to everyone; the commands
     * keep their own permission and economy checks.
     */
    static ClaimAction signAction(boolean waxed) {
        return waxed ? null : ClaimAction.BUILD;
    }

    // Blocks that do something when right-clicked without being a container. An explicit list,
    // because Material.isInteractable() is deprecated as incomplete. The tagged part reads Bukkit's
    // block tags, which need a running server; the rest is USABLE.
    static boolean usableByTag(Material type) {
        return Tag.DOORS.isTagged(type) || Tag.TRAPDOORS.isTagged(type) || Tag.FENCE_GATES.isTagged(type)
                || Tag.BUTTONS.isTagged(type) || Tag.BEDS.isTagged(type) || Tag.ANVIL.isTagged(type)
                || Tag.CANDLE_CAKES.isTagged(type);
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

    // Without the denial message, for checks over many blocks at once.
    private boolean permitted(Player player, UUID worldId, int x, int z, ClaimAction action) {
        long now = System.currentTimeMillis();
        Optional<ActiveClaim> claim = index.at(worldId, x, z, now);
        return claim.isEmpty() || ClaimPolicies.allowed(permissions.check(action,
                new PermissionContext(player.getUniqueId(), new ClaimPolicies.Target(claim.get(), now))));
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
