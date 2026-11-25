package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.identity.permission.PermissionRegistry;
import com.ourserver.gamecore.world.FarmlandTrampleListener;
import org.bukkit.ExplosionResult;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.data.BlockData;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.LargeFireball;
import org.bukkit.entity.Painting;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Wither;
import org.bukkit.entity.Zombie;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.block.TNTPrimeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PR 0 of Claim Settings: the claim permission behaviour on main b437c84 (after PR #77), pinned
 * before any setting can change it. Every default the Claim Settings design promises to keep must
 * match these tests, so a later PR that changes one of them has to change the test on purpose.
 *
 * <p>Events go through every {@link EventHandler} Bukkit would call, in priority order and honouring
 * {@code ignoreCancelled}, on the real {@link ClaimProtectionListener} and the server-wide
 * {@link FarmlandTrampleListener}, with the real claim index and GC-003 permission registry.
 *
 * <p>Layout: claim A covers x/z 0..15 (owner, a manager, a member); claim B, another owner's, covers
 * x 20..35 and has the same member as a Member too; x 16..19 is unclaimed; claim C at x 40..55 has
 * expired.
 */
class ClaimPermissionBaselineTest {

    private static final UUID WORLD_ID = UUID.fromString("00000000-0000-4000-8000-0000000000bb");
    private static final UUID OWNER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID MANAGER = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID MEMBER = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID VISITOR = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final UUID NEIGHBOUR = UUID.fromString("55555555-5555-4555-8555-555555555555");
    private static final UUID NEIGHBOURS_MEMBER = UUID.fromString("66666666-6666-4666-8666-666666666666");

    private static final long START = System.currentTimeMillis() - 60_000;
    private static final long END = System.currentTimeMillis() + 86_400_000L;
    private static final ActiveClaim CLAIM = new ActiveClaim(
            new Claim(UUID.randomUUID(), OWNER, ClaimArea.between(WORLD_ID, 0, 0, 15, 15), START, END),
            Map.of(MANAGER, ClaimRole.MANAGER, MEMBER, ClaimRole.MEMBER));
    private static final ActiveClaim OTHER = new ActiveClaim(
            new Claim(UUID.randomUUID(), NEIGHBOUR, ClaimArea.between(WORLD_ID, 20, 0, 35, 15), START, END),
            Map.of(NEIGHBOURS_MEMBER, ClaimRole.MEMBER));
    private static final ActiveClaim EXPIRED = new ActiveClaim(
            new Claim(UUID.randomUUID(), NEIGHBOUR, ClaimArea.between(WORLD_ID, 40, 0, 55, 15), START - 120_000, START),
            Map.of());

    private static final int IN_CLAIM = 5;
    private static final int IN_OTHER = 25;
    private static final int WILD = 17;
    private static final int IN_EXPIRED = 45;

    private static final List<UUID> ROLES = List.of(OWNER, MANAGER, MEMBER, VISITOR);

    private final ClaimProtectionListener claims;
    private final FarmlandTrampleListener farmland = new FarmlandTrampleListener();

    ClaimPermissionBaselineTest() {
        ClaimIndex index = new ClaimIndex();
        index.load(List.of(CLAIM, OTHER, EXPIRED));
        claims = new ClaimProtectionListener(index,
                PermissionRegistry.create(Logger.getLogger("test"), List.of(ClaimPolicies.provider())),
                ClaimProtectionBypassTest::usableByName);
    }

    // =====================================================================================
    // 1. The role matrix: Owner and Manager do everything, a Member opens and uses, a Visitor
    // does nothing. Unclaimed and expired land is open to all.

    /** What each kind of action asks for, as one event per action. */
    private static Map<String, Function<UUID, Event>> actionsAt(int x) {
        Map<String, Function<UUID, Event>> actions = new LinkedHashMap<>();
        actions.put("break a block (build)", actor -> new BlockBreakEvent(block(x, 64, 5, Material.STONE), player(actor)));
        actions.put("place a block (build)", actor -> place(actor, x));
        actions.put("hit an item frame (build)", actor -> new PlayerInteractEntityEvent(player(actor), entity(ItemFrame.class, x)));
        actions.put("use an armor stand (build)", actor -> new PlayerInteractEntityEvent(player(actor), entity(ArmorStand.class, x)));
        actions.put("lead a cow (build)", actor -> new PlayerInteractEntityEvent(player(actor), entity(Cow.class, x)));
        actions.put("open a chest (open_container)", actor -> click(actor, chest(x)));
        actions.put("open a door (use_block)", actor -> click(actor, block(x, 64, 5, Material.OAK_DOOR)));
        actions.put("flip a lever (use_block)", actor -> click(actor, block(x, 64, 5, Material.LEVER)));
        actions.put("step on a pressure plate (use_block)", actor -> new PlayerInteractEvent(player(actor), Action.PHYSICAL,
                null, block(x, 64, 5, Material.STONE_PRESSURE_PLATE), BlockFace.SELF, EquipmentSlot.HAND));
        return actions;
    }

    private static final Map<UUID, List<String>> ALLOWED_IN_CLAIM = Map.of(
            OWNER, List.of("break a block (build)", "place a block (build)", "hit an item frame (build)",
                    "use an armor stand (build)", "lead a cow (build)", "open a chest (open_container)",
                    "open a door (use_block)", "flip a lever (use_block)", "step on a pressure plate (use_block)"),
            MANAGER, List.of("break a block (build)", "place a block (build)", "hit an item frame (build)",
                    "use an armor stand (build)", "lead a cow (build)", "open a chest (open_container)",
                    "open a door (use_block)", "flip a lever (use_block)", "step on a pressure plate (use_block)"),
            MEMBER, List.of("open a chest (open_container)", "open a door (use_block)", "flip a lever (use_block)",
                    "step on a pressure plate (use_block)"),
            VISITOR, List.of());

    @Test
    void ownerAndManagerDoEverythingMemberOpensAndUsesVisitorNothing() {
        for (UUID actor : ROLES) {
            actionsAt(IN_CLAIM).forEach((name, action) -> {
                Event event = action.apply(actor);
                dispatch(event);
                assertEquals(ALLOWED_IN_CLAIM.get(actor).contains(name), allowed(event), role(actor) + ": " + name);
            });
        }
    }

    @Test
    void theRolesAreTheOnesInClaimRole() {
        assertEquals(List.of(true, true, true), allows(ClaimRole.OWNER));
        assertEquals(List.of(true, true, true), allows(ClaimRole.MANAGER));
        assertEquals(List.of(false, true, true), allows(ClaimRole.MEMBER), "build, open_container, use_block");
        assertEquals(List.of(false, false, false), allows(ClaimRole.VISITOR));
    }

    @Test
    void unclaimedAndExpiredLandIsOpenToEveryone() {
        for (int x : new int[] {WILD, IN_EXPIRED}) {
            for (UUID actor : ROLES) {
                actionsAt(x).forEach((name, action) -> {
                    Event event = action.apply(actor);
                    dispatch(event);
                    assertTrue(allowed(event), role(actor) + " at x " + x + ": " + name);
                });
            }
        }
    }

    @Test
    void aRoleCountsOnlyInTheClaimItWasGivenIn() {
        // Claim A's owner, manager and member are visitors in claim B; claim B's member is one there only.
        for (UUID actor : ROLES) {
            actionsAt(IN_OTHER).forEach((name, action) -> {
                Event event = action.apply(actor);
                dispatch(event);
                assertFalse(allowed(event), role(actor) + " of claim A in claim B: " + name);
            });
        }
        Event memberThere = click(NEIGHBOURS_MEMBER, chest(IN_OTHER));
        Event memberHere = click(NEIGHBOURS_MEMBER, chest(IN_CLAIM));
        dispatch(memberThere);
        dispatch(memberHere);
        assertTrue(allowed(memberThere), "claim B's member opens claim B's chest");
        assertFalse(allowed(memberHere), "claim B's member is a visitor in claim A");
    }

    // =====================================================================================
    // 2. The P0 fixes of PR #77 (C1-C4) still hold, for every role.

    @Test
    void c1DispensersCannotReachIntoAnotherClaim() {
        BlockDispenseEvent fromWild = dispense(WILD - 1, BlockFace.WEST); // x 16 facing x 15
        BlockDispenseEvent fromOther = dispense(20, BlockFace.WEST);      // claim B facing x 19 (wild): allowed
        BlockDispenseEvent inside = dispense(IN_CLAIM, BlockFace.EAST);

        dispatch(fromWild);
        dispatch(fromOther);
        dispatch(inside);

        assertTrue(fromWild.isCancelled(), "a dispenser in the wild facing into claim A");
        assertFalse(fromOther.isCancelled(), "a dispenser facing out of its own claim into the wild");
        assertFalse(inside.isCancelled(), "a dispenser inside its own claim");
    }

    @Test
    void c2OnlyBuildersEditSigns() {
        for (UUID actor : ROLES) {
            SignChangeEvent edit = new SignChangeEvent(sign(IN_CLAIM, false).getBlock(), player(actor),
                    new ArrayList<>(Arrays.asList(net.kyori.adventure.text.Component.text("x"),
                            net.kyori.adventure.text.Component.empty(), net.kyori.adventure.text.Component.empty(),
                            net.kyori.adventure.text.Component.empty())),
                    org.bukkit.block.sign.Side.FRONT);
            PlayerInteractEvent waxedClick = click(actor, sign(IN_CLAIM, true).getBlock());
            dispatch(edit);
            dispatch(waxedClick);
            assertEquals(builds(actor), !edit.isCancelled(), role(actor) + " edits a sign");
            assertNotEquals(Event.Result.DENY, waxedClick.useInteractedBlock(), role(actor) + " clicks a waxed command sign");
        }
    }

    @Test
    void c3GriefingMobsCannotChangeClaimedBlocks() {
        EntityChangeBlockEvent enderman = new EntityChangeBlockEvent(entity(Enderman.class, IN_CLAIM),
                block(IN_CLAIM, 64, 5, Material.GRASS_BLOCK), data(Material.AIR));
        EntityChangeBlockEvent wither = new EntityChangeBlockEvent(entity(Wither.class, IN_CLAIM),
                block(IN_CLAIM, 64, 5, Material.STONE), data(Material.AIR));
        EntityChangeBlockEvent villager = new EntityChangeBlockEvent(entity(Villager.class, IN_CLAIM),
                block(IN_CLAIM, 64, 5, Material.WHEAT), data(Material.AIR));
        EntityChangeBlockEvent wildEnderman = new EntityChangeBlockEvent(entity(Enderman.class, WILD),
                block(WILD, 64, 5, Material.GRASS_BLOCK), data(Material.AIR));

        for (Event event : List.of(enderman, wither, villager, wildEnderman)) {
            dispatch(event);
        }

        assertTrue(enderman.isCancelled(), "an enderman takes a claimed block");
        assertTrue(wither.isCancelled(), "a wither breaks a claimed block");
        assertFalse(villager.isCancelled(), "a villager farms");
        assertFalse(wildEnderman.isCancelled(), "an enderman in the wild");
    }

    @Test
    void c4ToolsThatChangeBlocksNeedBuild() {
        Map<Material, Material> changes = Map.of(Material.OAK_LOG, Material.STRIPPED_OAK_LOG, Material.GRASS_BLOCK,
                Material.DIRT_PATH, Material.DIRT, Material.FARMLAND, Material.COPPER_BLOCK, Material.WAXED_COPPER_BLOCK);
        changes.forEach((from, to) -> {
            for (UUID actor : ROLES) {
                EntityChangeBlockEvent change = new EntityChangeBlockEvent(player(actor), block(IN_CLAIM, 64, 5, from), data(to));
                dispatch(change);
                assertEquals(builds(actor), !change.isCancelled(), role(actor) + ": " + from + " to " + to);
            }
        });
    }

    // =====================================================================================
    // 3. Harvesting: a Member picks berries (use_block) but does not harvest crops (build).

    private static final List<Material> CROPS = List.of(Material.WHEAT, Material.CARROTS, Material.POTATOES,
            Material.BEETROOTS, Material.NETHER_WART, Material.MELON, Material.PUMPKIN, Material.COCOA,
            Material.SUGAR_CANE, Material.CACTUS, Material.BAMBOO, Material.TORCHFLOWER, Material.PITCHER_CROP);

    @Test
    void membersPickBerriesVisitorsDoNot() {
        for (Material berries : List.of(Material.SWEET_BERRY_BUSH, Material.CAVE_VINES, Material.CAVE_VINES_PLANT)) {
            for (UUID actor : ROLES) {
                PlayerHarvestBlockEvent pick = new PlayerHarvestBlockEvent(player(actor), block(IN_CLAIM, 64, 5, berries),
                        EquipmentSlot.HAND, new ArrayList<>());
                PlayerInteractEvent click = click(actor, block(IN_CLAIM, 64, 5, berries));
                dispatch(pick);
                dispatch(click);
                boolean expected = actor != VISITOR;
                assertEquals(expected, !pick.isCancelled(), role(actor) + " picks " + berries);
                assertEquals(expected, click.useInteractedBlock() != Event.Result.DENY, role(actor) + " clicks " + berries);
            }
        }
    }

    @Test
    void harvestingCropsIsBreakingThemSoOnlyBuildersMay() {
        for (Material crop : CROPS) {
            for (UUID actor : ROLES) {
                BlockBreakEvent harvest = new BlockBreakEvent(block(IN_CLAIM, 64, 5, crop), player(actor));
                dispatch(harvest);
                assertEquals(builds(actor), !harvest.isCancelled(), role(actor) + " harvests " + crop);
            }
            BlockBreakEvent wild = new BlockBreakEvent(block(WILD, 64, 5, crop), player(VISITOR));
            dispatch(wild);
            assertFalse(wild.isCancelled(), crop + " in the wild");
        }
    }

    @Test
    void villagersStillHarvestAndReplantInsideAClaim() {
        EntityChangeBlockEvent harvest = new EntityChangeBlockEvent(entity(Villager.class, IN_CLAIM),
                block(IN_CLAIM, 64, 5, Material.WHEAT), data(Material.AIR));
        EntityChangeBlockEvent replant = new EntityChangeBlockEvent(entity(Villager.class, IN_CLAIM),
                block(IN_CLAIM, 64, 5, Material.AIR), data(Material.WHEAT));
        dispatch(harvest);
        dispatch(replant);
        assertFalse(harvest.isCancelled());
        assertFalse(replant.isCancelled());
    }

    // =====================================================================================
    // 4. Explosions today: claimed blocks are taken off every explosion's list, whatever caused
    // it and whoever lit it; unclaimed and expired blocks still explode. There is no TNT or mob
    // explosion setting yet (Claim Settings PR 3).

    private static final List<Class<? extends Entity>> EXPLODERS = List.of(TNTPrimed.class, Creeper.class,
            ExplosiveMinecart.class, EnderCrystal.class, Wither.class, LargeFireball.class);

    @Test
    void noExplosionBreaksClaimedBlocksButUnclaimedOnesStillExplode() {
        for (Class<? extends Entity> type : EXPLODERS) {
            Block claimed = block(IN_CLAIM, 64, 5, Material.STONE);
            Block other = block(IN_OTHER, 64, 5, Material.STONE);
            Block wild = block(WILD, 64, 5, Material.STONE);
            Block expired = block(IN_EXPIRED, 64, 5, Material.STONE);
            EntityExplodeEvent blast = new EntityExplodeEvent(entity(type, WILD), new Location(WORLD, WILD, 64, 5),
                    new ArrayList<>(List.of(claimed, other, wild, expired)), 1f, ExplosionResult.DESTROY);

            dispatch(blast);

            assertFalse(blast.isCancelled(), type.getSimpleName() + ": the explosion itself still happens");
            assertEquals(List.of(wild, expired), blast.blockList(), type.getSimpleName() + " broke a claimed block");
        }
    }

    @Test
    void evenTheOwnersOwnTntInsideTheirClaimBreaksNoClaimedBlock() {
        // TNT carries no "who lit it" check today: the owner's TNT, redstone TNT and a visitor's are the same.
        Block claimed = block(IN_CLAIM, 64, 5, Material.STONE);
        EntityExplodeEvent ownersTnt = new EntityExplodeEvent(tnt(IN_CLAIM, player(OWNER)), new Location(WORLD, IN_CLAIM, 64, 5),
                new ArrayList<>(List.of(claimed)), 1f, ExplosionResult.DESTROY);
        EntityExplodeEvent redstoneTnt = new EntityExplodeEvent(tnt(IN_CLAIM, null), new Location(WORLD, IN_CLAIM, 64, 5),
                new ArrayList<>(List.of(claimed)), 1f, ExplosionResult.DESTROY);

        dispatch(ownersTnt);
        dispatch(redstoneTnt);

        assertTrue(ownersTnt.blockList().isEmpty(), "the owner's own TNT");
        assertTrue(redstoneTnt.blockList().isEmpty(), "TNT lit by redstone");
    }

    @Test
    void bedAndRespawnAnchorBlastsBreakNoClaimedBlock() {
        Block claimed = block(IN_CLAIM, 64, 5, Material.STONE);
        Block wild = block(WILD, 64, 5, Material.STONE);
        BlockExplodeEvent bed = new BlockExplodeEvent(block(WILD - 1, 64, 5, Material.AIR), null,
                new ArrayList<>(List.of(claimed, wild)), 1f, ExplosionResult.DESTROY);

        dispatch(bed);

        assertEquals(List.of(wild), bed.blockList());
    }

    @Test
    void primingTntIsNotCheckedOnlyLightingItByHandIs() {
        // No TNTPrimeEvent handler yet: redstone, fire, dispensers and players all prime TNT.
        for (TNTPrimeEvent.PrimeCause cause : TNTPrimeEvent.PrimeCause.values()) {
            TNTPrimeEvent prime = new TNTPrimeEvent(block(IN_CLAIM, 64, 5, Material.TNT), cause,
                    cause == TNTPrimeEvent.PrimeCause.PLAYER ? player(VISITOR) : null, null);
            dispatch(prime);
            assertFalse(prime.isCancelled(), "TNTPrimeEvent " + cause);
        }
        // Flint and steel on TNT is a player block change (P0-C4): build.
        for (UUID actor : ROLES) {
            EntityChangeBlockEvent light = new EntityChangeBlockEvent(player(actor), block(IN_CLAIM, 64, 5, Material.TNT),
                    data(Material.AIR));
            dispatch(light);
            assertEquals(builds(actor), !light.isCancelled(), role(actor) + " lights TNT");
        }
    }

    @Test
    void hangingDecorationsAreProtectedFromPlayersButNotYetFromExplosions() {
        for (Class<? extends Hanging> type : List.of(ItemFrame.class, Painting.class)) {
            for (UUID actor : ROLES) {
                HangingBreakByEntityEvent byPlayer = new HangingBreakByEntityEvent(entity(type, IN_CLAIM), player(actor),
                        damageSource(), HangingBreakEvent.RemoveCause.ENTITY);
                dispatch(byPlayer);
                assertEquals(builds(actor), !byPlayer.isCancelled(), role(actor) + " breaks a " + type.getSimpleName());
            }
            // Claim Settings PR 3 cancels these while mob explosion damage is off.
            HangingBreakByEntityEvent creeper = new HangingBreakByEntityEvent(entity(type, IN_CLAIM),
                    entity(Creeper.class, IN_CLAIM), damageSource(), HangingBreakEvent.RemoveCause.EXPLOSION);
            HangingBreakEvent blast = new HangingBreakEvent(entity(type, IN_CLAIM), HangingBreakEvent.RemoveCause.EXPLOSION);
            dispatch(creeper);
            dispatch(blast);
            assertFalse(creeper.isCancelled(), "today a creeper blast still breaks a " + type.getSimpleName());
            assertFalse(blast.isCancelled(), "today a block blast still breaks a " + type.getSimpleName());
        }
    }

    // =====================================================================================
    // 5. Auto-Sell Terminal and Crafter: their blocks are containers to claim protection. The
    // terminal's own rules and the Crafter's mode switch are in TerminalAccessBaselineTest and
    // CrafterAccessBaselineTest, next to the package-private code they check.

    @Test
    void membersOpenATerminalOrCrafterButOnlyBuildersBreakOne() {
        for (UUID actor : ROLES) {
            for (Block container : List.of(terminalBarrel(IN_CLAIM), crafter(IN_CLAIM))) {
                PlayerInteractEvent open = click(actor, container);
                BlockBreakEvent breaking = new BlockBreakEvent(container, player(actor));
                dispatch(open);
                dispatch(breaking);
                assertEquals(actor != VISITOR, allowed(open), role(actor) + " opens a " + container.getType());
                assertEquals(builds(actor), allowed(breaking), role(actor) + " breaks a " + container.getType());
            }
        }
    }

    // =====================================================================================
    // 6. Farmland is never trampled, by anyone, anywhere; it still dries out.

    @Test
    void nobodyTramplesFarmlandInClaimsOrTheWild() {
        List<Entity> walkers = new ArrayList<>();
        ROLES.forEach(actor -> walkers.add(player(actor)));
        for (Class<? extends Entity> mob : List.of(Zombie.class, Cow.class, Sheep.class, Villager.class)) {
            walkers.add(entity(mob, IN_CLAIM));
        }
        for (Entity walker : walkers) {
            for (int x : new int[] {IN_CLAIM, IN_OTHER, WILD, IN_EXPIRED}) {
                EntityChangeBlockEvent step = new EntityChangeBlockEvent(walker, block(x, 64, 5, Material.FARMLAND),
                        data(Material.DIRT));
                dispatch(step);
                assertTrue(step.isCancelled(), walker + " trampled farmland at x " + x);
            }
        }
    }

    @Test
    void farmlandStillDriesOutAndCanStillBeTilledByBuilders() {
        BlockFadeEvent dry = new BlockFadeEvent(block(IN_CLAIM, 64, 5, Material.FARMLAND), null);
        dispatch(dry);
        assertFalse(dry.isCancelled(), "drying out is vanilla");

        for (UUID actor : ROLES) {
            EntityChangeBlockEvent till = new EntityChangeBlockEvent(player(actor), block(IN_CLAIM, 64, 5, Material.DIRT),
                    data(Material.FARMLAND));
            dispatch(till);
            assertEquals(builds(actor), !till.isCancelled(), role(actor) + " tills");
        }
    }

    // --- expectations

    private static boolean builds(UUID actor) {
        return actor == OWNER || actor == MANAGER;
    }

    private static String role(UUID actor) {
        return CLAIM.roleOf(actor) + (actor == NEIGHBOURS_MEMBER ? " (claim B member)" : "");
    }

    private static List<Boolean> allows(ClaimRole role) {
        return Arrays.stream(ClaimAction.values()).map(role::allows).toList();
    }

    private static boolean allowed(Event event) {
        if (event instanceof PlayerInteractEvent click) {
            return click.useInteractedBlock() != Event.Result.DENY && !click.isCancelled();
        }
        return !((Cancellable) event).isCancelled();
    }

    // --- dispatch like Bukkit, without a server

    private void dispatch(Event event) {
        record Bound(Listener listener, Method method) {
        }
        List<Bound> handlers = new ArrayList<>();
        for (Listener listener : List.of(claims, farmland)) {
            for (Method method : listener.getClass().getDeclaredMethods()) {
                if (method.isAnnotationPresent(EventHandler.class) && method.getParameterCount() == 1
                        && method.getParameterTypes()[0].isAssignableFrom(event.getClass())) {
                    handlers.add(new Bound(listener, method));
                }
            }
        }
        handlers.sort(Comparator.comparingInt(handler -> handler.method().getAnnotation(EventHandler.class).priority().getSlot()));
        for (Bound handler : handlers) {
            if (handler.method().getAnnotation(EventHandler.class).ignoreCancelled()
                    && event instanceof Cancellable cancellable && cancellable.isCancelled()) {
                continue;
            }
            try {
                handler.method().setAccessible(true);
                handler.method().invoke(handler.listener(), event);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(handler.method().getName() + " failed", e);
            }
        }
    }

    // --- fakes

    private static final World WORLD = proxy(World.class, (name, args) -> switch (name) {
        case "getUID" -> WORLD_ID;
        case "getName" -> "world";
        default -> null;
    });

    private static Block block(int x, int y, int z, Material type) {
        return block(x, y, z, type, null, null);
    }

    private static Block block(int x, int y, int z, Material type, BlockFace facing, BlockState state) {
        BlockData data = facing == null ? data(type)
                : proxy(org.bukkit.block.data.type.Dispenser.class, (name, args) -> name.equals("getFacing") ? facing : null);
        return proxy(Block.class, (name, args) -> switch (name) {
            case "getWorld" -> WORLD;
            case "getX" -> x;
            case "getY" -> y;
            case "getZ" -> z;
            case "getType" -> type;
            case "getBlockData" -> data;
            case "getState" -> state;
            case "getLocation" -> new Location(WORLD, x, y, z);
            case "getRelative" -> {
                if (args.length == 1 && args[0] instanceof BlockFace face) {
                    yield block(x + face.getModX(), y + face.getModY(), z + face.getModZ(), Material.AIR);
                }
                yield null;
            }
            default -> null;
        });
    }

    private static BlockData data(Material type) {
        return proxy(BlockData.class, (name, args) -> name.equals("getMaterial") ? type : null);
    }

    private static Block chest(int x) {
        return block(x, 64, 5, Material.CHEST, null, proxy(org.bukkit.block.Chest.class, (name, args) -> null));
    }

    /** An Auto-Sell Terminal is a barrel to claim protection; its stored terminal fields do not matter here. */
    private static Block terminalBarrel(int x) {
        return block(x, 64, 5, Material.BARREL, null, proxy(org.bukkit.block.Barrel.class, (name, args) -> null));
    }

    private static Block crafter(int x) {
        return block(x, 64, 5, Material.CRAFTER, null, proxy(org.bukkit.block.Crafter.class, (name, args) -> null));
    }

    private static Sign sign(int x, boolean waxed) {
        Block[] holder = new Block[1];
        Sign sign = proxy(Sign.class, (name, args) -> switch (name) {
            case "isWaxed" -> waxed;
            case "getBlock" -> holder[0];
            default -> null;
        });
        holder[0] = block(x, 64, 5, Material.OAK_SIGN, null, sign);
        return sign;
    }

    private static Player player(UUID id) {
        return proxy(Player.class, (name, args) -> switch (name) {
            case "getUniqueId" -> id;
            case "getName" -> "player-" + id.toString().substring(0, 4);
            default -> null;
        });
    }

    private static <T extends Entity> T entity(Class<T> type, int x) {
        return proxy(type, (name, args) -> switch (name) {
            case "getUniqueId" -> UUID.randomUUID();
            case "getWorld" -> WORLD;
            case "getLocation" -> new Location(WORLD, x, 64, 5);
            default -> null;
        });
    }

    private static TNTPrimed tnt(int x, Entity source) {
        return proxy(TNTPrimed.class, (name, args) -> switch (name) {
            case "getUniqueId" -> UUID.randomUUID();
            case "getWorld" -> WORLD;
            case "getLocation" -> new Location(WORLD, x, 64, 5);
            case "getSource" -> source;
            default -> null;
        });
    }

    private static DamageSource damageSource() {
        return proxy(DamageSource.class, (name, args) -> null);
    }

    private static BlockPlaceEvent place(UUID actor, int x) {
        Block placed = block(x, 64, 5, Material.STONE);
        return new BlockPlaceEvent(placed, null, block(x, 63, 5, Material.STONE), item(Material.STONE), player(actor), true,
                EquipmentSlot.HAND);
    }

    private static PlayerInteractEvent click(UUID actor, Block block) {
        return new PlayerInteractEvent(player(actor), Action.RIGHT_CLICK_BLOCK, null, block, BlockFace.NORTH,
                EquipmentSlot.HAND);
    }

    private static BlockDispenseEvent dispense(int x, BlockFace facing) {
        return new BlockDispenseEvent(block(x, 64, 5, Material.DISPENSER, facing, null), item(Material.WATER_BUCKET),
                new Vector());
    }

    /** A held item without a server: only its type is read. */
    private static ItemStack item(Material type) {
        return new ItemStack() {
            @Override
            public Material getType() {
                return type;
            }

            @Override
            public int getAmount() {
                return 1;
            }

            @Override
            public boolean isEmpty() {
                return false;
            }
        };
    }

    private interface Handler {
        Object handle(String method, Object[] args);
    }

    private static <T> T proxy(Class<T> type, Handler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> type.getSimpleName();
                    default -> {
                        Object value = handler.handle(method.getName(), args == null ? new Object[0] : args);
                        if (value == null && method.getReturnType().isPrimitive()) {
                            Class<?> r = method.getReturnType();
                            yield r == boolean.class ? false : r == void.class ? null : r == long.class ? 0L
                                    : r == double.class ? 0d : r == float.class ? 0f : 0;
                        }
                        yield value;
                    }
                }));
    }
}
