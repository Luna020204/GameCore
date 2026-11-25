package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.identity.permission.PermissionRegistry;
import io.papermc.paper.event.block.PlayerShearBlockEvent;
import io.papermc.paper.event.player.PlayerOpenSignEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.TreeType;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Bee;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Fox;
import org.bukkit.entity.Player;
import org.bukkit.entity.Rabbit;
import org.bukkit.entity.Ravager;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.Silverfish;
import org.bukkit.entity.Turtle;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Vindicator;
import org.bukkit.entity.Wither;
import org.bukkit.entity.Zombie;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityBreakDoorEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0 claim protection bypasses C1-C3 (found 2026-11-24 on main 2803cc6, where the first test of
 * each group failed) and the vanilla behaviour their fixes must keep.
 *
 * <p>Each event is sent through every {@link EventHandler} of the real {@link ClaimProtectionListener}
 * that Bukkit would call for it (same parameter type or a supertype, in priority order, honouring
 * {@code ignoreCancelled}), with the real claim index and the real GC-003 permission registry.
 *
 * <p>Layout: claim A covers x/z 0..15 (owner, manager, member); claim B, another owner's, covers
 * x 20..35; x 16..19 is unclaimed land between them.
 */
class ClaimProtectionBypassTest {

    private static final UUID WORLD_ID = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final UUID OWNER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID MANAGER = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID MEMBER = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID VISITOR = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final UUID NEIGHBOUR = UUID.fromString("55555555-5555-4555-8555-555555555555");

    private static final long START = System.currentTimeMillis() - 60_000;
    private static final long END = System.currentTimeMillis() + 86_400_000L;
    private static final ActiveClaim CLAIM = new ActiveClaim(
            new Claim(UUID.randomUUID(), OWNER, ClaimArea.between(WORLD_ID, 0, 0, 15, 15), START, END),
            Map.of(MANAGER, ClaimRole.MANAGER, MEMBER, ClaimRole.MEMBER));
    private static final ActiveClaim OTHER = new ActiveClaim(
            new Claim(UUID.randomUUID(), NEIGHBOUR, ClaimArea.between(WORLD_ID, 20, 0, 35, 15), START, END), Map.of());

    private final ClaimProtectionListener listener;

    ClaimProtectionBypassTest() {
        ClaimIndex index = new ClaimIndex();
        index.load(List.of(CLAIM, OTHER));
        listener = new ClaimProtectionListener(index,
                PermissionRegistry.create(Logger.getLogger("test"), List.of(ClaimPolicies.provider())),
                ClaimProtectionBypassTest::usableByName);
    }

    /**
     * The server reads Bukkit's block tags (doors, trapdoors, fence_gates, buttons, beds, anvil,
     * candle_cakes), which need a running server. These name rules give the same blocks: compared on
     * 2026-11-24 with the tag files in the Paper 26.3-205 server jar, they matched every tag exactly,
     * except STRAW_BED, which ends in _BED but is not in the beds tag.
     */
    static boolean usableByName(Material type) {
        String name = type.name();
        return name.endsWith("_DOOR") || name.endsWith("_TRAPDOOR") || name.endsWith("_FENCE_GATE")
                || name.endsWith("_BUTTON") || (name.endsWith("_BED") && type != Material.STRAW_BED)
                || type == Material.ANVIL || type == Material.CHIPPED_ANVIL || type == Material.DAMAGED_ANVIL
                || type == Material.CANDLE_CAKE || name.endsWith("_CANDLE_CAKE");
    }

    // =====================================================================================
    // C1. Dispensers. A dispensed bucket (filled or empty), shulker box, pumpkin, skull or powder
    // snow fires only BlockDispenseEvent and then changes the block in front (Paper 26.3-205).

    private static final List<Material> DISPENSED = List.of(Material.WATER_BUCKET, Material.LAVA_BUCKET,
            Material.BUCKET, Material.POWDER_SNOW_BUCKET, Material.SHULKER_BOX, Material.CARVED_PUMPKIN,
            Material.WITHER_SKELETON_SKULL, Material.FLINT_AND_STEEL, Material.SHEARS, Material.HONEYCOMB);

    @Test
    void aDispenserOutsideAClaimCannotPlaceIntoIt() {
        Block dispenser = block(16, 64, 5, Material.DISPENSER, BlockFace.WEST); // its front is x = 15, inside
        BlockDispenseEvent event = new BlockDispenseEvent(dispenser, null, new Vector());

        dispatch(event);

        assertTrue(event.isCancelled(), "lava, water or a block would be placed inside the claim from outside");
    }

    @Test
    void placingAndTakingFluidsAndBlocksAcrossTheEdgeAreBothStopped() {
        for (Material item : DISPENSED) {
            BlockDispenseEvent event = new BlockDispenseEvent(block(16, 64, 5, Material.DISPENSER, BlockFace.WEST),
                    item(item), new Vector(15, 64, 5));
            dispatch(event);
            assertTrue(event.isCancelled(), item + " from outside into the claim");
        }
    }

    @Test
    void aDispenserInAnotherClaimCannotReachIntoThisOne() {
        // Claim B's edge is x = 20; a dispenser there facing west reaches x = 19 (unclaimed), not claim A.
        BlockDispenseEvent intoGap = new BlockDispenseEvent(block(20, 64, 5, Material.DISPENSER, BlockFace.WEST), null, new Vector());
        dispatch(intoGap);
        assertFalse(intoGap.isCancelled(), "claim B's own dispenser facing unclaimed land");

        BlockDispenseEvent intoB = new BlockDispenseEvent(block(19, 64, 5, Material.DISPENSER, BlockFace.EAST), null, new Vector());
        dispatch(intoB);
        assertTrue(intoB.isCancelled(), "from unclaimed land into claim B");

        BlockDispenseEvent bIntoGapThenA = new BlockDispenseEvent(block(20, 64, 5, Material.DISPENSER, BlockFace.WEST),
                item(Material.LAVA_BUCKET), new Vector());
        dispatch(bIntoGapThenA);
        assertFalse(bIntoGapThenA.isCancelled(), "lava placed in the gap; its flow into claim A is BlockFromToEvent (below)");
    }

    @Test
    void dispensersInsideTheirOwnClaimOrInTheWildStillWork() {
        for (Material item : DISPENSED) {
            BlockDispenseEvent ownClaim = new BlockDispenseEvent(block(5, 64, 5, Material.DISPENSER, BlockFace.EAST), item(item), new Vector());
            BlockDispenseEvent wild = new BlockDispenseEvent(block(17, 64, 5, Material.DISPENSER, BlockFace.EAST), item(item), new Vector());
            BlockDispenseEvent outward = new BlockDispenseEvent(block(15, 64, 5, Material.DISPENSER, BlockFace.EAST), item(item), new Vector());
            BlockDispenseEvent alongTheEdge = new BlockDispenseEvent(block(16, 64, 5, Material.DISPENSER, BlockFace.NORTH), item(item), new Vector());

            dispatch(ownClaim);
            dispatch(wild);
            dispatch(outward);
            dispatch(alongTheEdge);

            assertFalse(ownClaim.isCancelled(), item + ": an owner's dispenser farm inside the claim");
            assertFalse(wild.isCancelled(), item + ": unclaimed land is not protected");
            assertFalse(outward.isCancelled(), item + ": a claim's dispenser facing out of it");
            assertFalse(alongTheEdge.isCancelled(), item + ": outside, facing along the edge, front still outside");
        }
    }

    @Test
    void droppersStillMoveItemsAcrossTheEdge() {
        BlockDispenseEvent dropper = new BlockDispenseEvent(block(16, 64, 5, Material.DROPPER, BlockFace.WEST),
                item(Material.WATER_BUCKET), new Vector());

        dispatch(dropper);

        assertFalse(dropper.isCancelled(), "a dropper only drops or passes items, it changes no block");
    }

    // C1, beyond the block in front: dispensed bone meal fires BlockFertilizeEvent/StructureGrowEvent
    // with every block it changes, which reaches past the front block.

    @Test
    void boneMealFromADispenserDoesNotSpreadIntoAClaim() {
        BlockState inClaim = state(15, 64, 5);
        BlockState wild = state(17, 64, 5);
        BlockState otherClaim = state(20, 64, 5);
        BlockFertilizeEvent event = new BlockFertilizeEvent(block(16, 64, 5, Material.GRASS_BLOCK, null), null,
                new ArrayList<>(List.of(inClaim, wild, otherClaim)));

        dispatch(event);

        assertFalse(event.isCancelled(), "the grass outside still grows");
        assertEquals(List.of(wild), event.getBlocks(), "only unclaimed blocks change");
    }

    @Test
    void aTreeGrowingNextToAClaimDoesNotGrowIntoIt() {
        BlockState log = state(16, 64, 5);
        BlockState leavesInClaim = state(15, 66, 5);
        BlockState leavesOutside = state(17, 66, 5);
        StructureGrowEvent event = new StructureGrowEvent(new Location(WORLD, 16, 64, 5), TreeType.TREE, true, null,
                new ArrayList<>(List.of(log, leavesInClaim, leavesOutside)));

        dispatch(event);

        assertFalse(event.isCancelled());
        assertEquals(List.of(log, leavesOutside), event.getBlocks());
    }

    @Test
    void treesAndBoneMealInsideTheOwnersClaimGrowWhole() {
        List<BlockState> tree = List.of(state(5, 64, 5), state(6, 66, 5), state(4, 66, 5));
        StructureGrowEvent natural = new StructureGrowEvent(new Location(WORLD, 5, 64, 5), TreeType.TREE, false, null,
                new ArrayList<>(tree));
        BlockFertilizeEvent farm = new BlockFertilizeEvent(block(5, 64, 5, Material.WHEAT, null), null,
                new ArrayList<>(tree));

        dispatch(natural);
        dispatch(farm);

        assertEquals(tree, natural.getBlocks(), "a sapling in the claim");
        assertEquals(tree, farm.getBlocks(), "the owner's own bone meal dispenser farm");
    }

    @Test
    void playersFertilizeOnlyWhereTheyMayBuild() {
        for (UUID actor : List.of(OWNER, MANAGER)) {
            BlockFertilizeEvent own = new BlockFertilizeEvent(block(5, 64, 5, Material.WHEAT, null), player(actor),
                    new ArrayList<>(List.of(state(5, 64, 5), state(6, 64, 5))));
            dispatch(own);
            assertFalse(own.isCancelled(), actor + " in their own claim");
            assertEquals(2, own.getBlocks().size());
        }
        for (UUID actor : List.of(MEMBER, VISITOR)) {
            BlockFertilizeEvent other = new BlockFertilizeEvent(block(5, 64, 5, Material.WHEAT, null), player(actor),
                    new ArrayList<>(List.of(state(5, 64, 5))));
            dispatch(other);
            assertTrue(other.isCancelled(), actor + " cannot grow blocks in someone else's claim");
        }
        BlockState wild = state(17, 64, 5);
        BlockFertilizeEvent edge = new BlockFertilizeEvent(block(16, 64, 5, Material.GRASS_BLOCK, null), player(VISITOR),
                new ArrayList<>(List.of(state(15, 64, 5), wild)));
        dispatch(edge);
        assertFalse(edge.isCancelled(), "a visitor's bone meal in the wild still works");
        assertEquals(List.of(wild), edge.getBlocks(), "but not into the claim");
    }

    // =====================================================================================
    // C2. Signs. Right-click: PlayerInteractEvent, then Player#mayBuild, then PlayerOpenSignEvent;
    // dye, glow ink and honeycomb apply in SignBlock#useItemOn; the new text is SignChangeEvent.

    @Test
    void aVisitorOrMemberCannotRewriteASignInsideAClaim() {
        for (UUID actor : List.of(VISITOR, MEMBER)) {
            SignChangeEvent event = signText(actor, 5, 5);
            dispatch(event);
            assertTrue(event.isCancelled(), actor + " edited a sign in someone else's claim");
        }
    }

    @Test
    void ownersManagersAndAnyoneOutsideClaimsStillEditSigns() {
        for (UUID actor : List.of(OWNER, MANAGER)) {
            SignChangeEvent text = signText(actor, 5, 5);
            PlayerOpenSignEvent open = signOpen(actor, 5, 5, false);
            dispatch(text);
            dispatch(open);
            assertFalse(text.isCancelled(), actor + " in their own claim");
            assertFalse(open.isCancelled(), actor + " opens the editor");
        }
        SignChangeEvent wild = signText(VISITOR, 17, 5);
        dispatch(wild);
        assertFalse(wild.isCancelled(), "unclaimed land");
    }

    @Test
    void theEditorDoesNotOpenForVisitorsOrMembers() {
        for (UUID actor : List.of(VISITOR, MEMBER)) {
            PlayerOpenSignEvent open = signOpen(actor, 5, 5, false);
            dispatch(open);
            assertTrue(open.isCancelled(), actor + " opened the editor");
        }
    }

    @Test
    void rightClickingAnUnwaxedSignWithOrWithoutDyeOrWaxNeedsBuild() {
        for (Material held : Arrays.asList(null, Material.RED_DYE, Material.GLOW_INK_SAC, Material.INK_SAC, Material.HONEYCOMB)) {
            for (UUID actor : List.of(VISITOR, MEMBER)) {
                PlayerInteractEvent click = signClick(actor, 5, 5, false, held);
                dispatch(click);
                assertEquals(Event.Result.DENY, click.useInteractedBlock(), actor + " with " + held);
            }
            for (UUID actor : List.of(OWNER, MANAGER)) {
                PlayerInteractEvent click = signClick(actor, 5, 5, false, held);
                dispatch(click);
                assertNotEquals(Event.Result.DENY, click.useInteractedBlock(), actor + " with " + held);
            }
            PlayerInteractEvent wild = signClick(VISITOR, 17, 5, false, held);
            dispatch(wild);
            assertNotEquals(Event.Result.DENY, wild.useInteractedBlock(), "a sign in unclaimed land with " + held);
        }
    }

    @Test
    void anyoneCanClickAWaxedCommandSign() {
        for (UUID actor : List.of(VISITOR, MEMBER, OWNER, MANAGER)) {
            for (Material held : Arrays.asList(null, Material.RED_DYE, Material.HONEYCOMB)) {
                PlayerInteractEvent click = signClick(actor, 5, 5, true, held);
                dispatch(click);
                assertNotEquals(Event.Result.DENY, click.useInteractedBlock(),
                        actor + " with " + held + ": a waxed sign cannot change, its click commands run as before");
            }
        }
        assertNull(ClaimProtectionListener.signAction(true));
        assertEquals(ClaimAction.BUILD, ClaimProtectionListener.signAction(false));
    }

    @Test
    void pluginOpenedSignEditorsAreLeftToThatPlugin() {
        PlayerOpenSignEvent byPlugin = new PlayerOpenSignEvent(player(VISITOR), sign(5, 5, false), Side.FRONT,
                PlayerOpenSignEvent.Cause.PLUGIN);
        dispatch(byPlugin);
        assertFalse(byPlugin.isCancelled());
    }

    // =====================================================================================
    // C3. Mobs. WitherBoss, Enderman take/leave, Ravager, Silverfish and BreakDoorGoal call
    // EntityChangeBlockEvent (Paper 26.3-205); EntityBreakDoorEvent shares its handler list.

    @Test
    void griefingMobsCannotChangeBlocksInsideAClaim() {
        for (Class<? extends Entity> type : List.of(Wither.class, Enderman.class, Ravager.class, Silverfish.class)) {
            EntityChangeBlockEvent event = new EntityChangeBlockEvent(entity(type), block(5, 64, 5, Material.STONE, null), data());
            dispatch(event);
            assertTrue(event.isCancelled(), type.getSimpleName() + " changed a claimed block");
        }
        EntityBreakDoorEvent door = new EntityBreakDoorEvent(entity(Zombie.class), block(5, 64, 5, Material.OAK_DOOR, null), data());
        dispatch(door);
        assertTrue(door.isCancelled(), "a zombie broke a claimed door");
        EntityBreakDoorEvent vindicator = new EntityBreakDoorEvent(entity(Vindicator.class), block(5, 64, 5, Material.OAK_DOOR, null), data());
        dispatch(vindicator);
        assertTrue(vindicator.isCancelled(), "a vindicator in a raid broke a claimed door");
    }

    @Test
    void anEndermanCannotDropABlockIntoAClaimEither() {
        EntityChangeBlockEvent leave = new EntityChangeBlockEvent(entity(Enderman.class), block(5, 64, 5, Material.AIR, null), data());
        dispatch(leave);
        assertTrue(leave.isCancelled());
    }

    @Test
    void villagersAnimalsAndFallingBlocksKeepTheirVanillaBehaviour() {
        for (Class<? extends Entity> type : List.of(Villager.class, Sheep.class, Bee.class, Fox.class, Rabbit.class,
                Turtle.class, FallingBlock.class)) {
            EntityChangeBlockEvent event = new EntityChangeBlockEvent(entity(type), block(5, 64, 5, Material.WHEAT, null), data());
            dispatch(event);
            assertFalse(event.isCancelled(), type.getSimpleName() + " in the owner's claim");
        }
    }

    @Test
    void mobsOutsideClaimsAreLeftToVanilla() {
        for (Class<? extends Entity> type : List.of(Wither.class, Enderman.class, Ravager.class, Silverfish.class)) {
            EntityChangeBlockEvent event = new EntityChangeBlockEvent(entity(type), block(17, 64, 5, Material.STONE, null), data());
            dispatch(event);
            assertFalse(event.isCancelled(), type.getSimpleName() + " in unclaimed land");
        }
        EntityBreakDoorEvent door = new EntityBreakDoorEvent(entity(Zombie.class), block(17, 64, 5, Material.OAK_DOOR, null), data());
        dispatch(door);
        assertFalse(door.isCancelled(), "a door in unclaimed land");
    }

    // =====================================================================================
    // C4. Tools and harvesting. In Paper 26.3 the axe, shovel and hoe conversions are data
    // (BlockTransformers) applied by BlockTransformer#transformBlock, which calls
    // EntityChangeBlockEvent with the player before the block changes; so do honeycomb waxing,
    // water bottles on dirt, brushing, glow berries and flint on TNT. Shears on pumpkins and
    // beehives fire PlayerShearBlockEvent, berry picking PlayerHarvestBlockEvent. A glass bottle on a
    // beehive, a spawn egg on a spawner, a dragon egg and shears on a vine tip fire nothing but
    // PlayerInteractEvent, and the dragon egg's jump is a BlockFromToEvent.

    private static final List<Material> TOOL_TARGETS = List.of(Material.OAK_LOG, Material.OXIDIZED_COPPER,
            Material.WAXED_COPPER_BLOCK, Material.COPPER_BLOCK, Material.GRASS_BLOCK, Material.DIRT,
            Material.ROOTED_DIRT, Material.SUSPICIOUS_SAND, Material.TNT, Material.CAMPFIRE);

    @Test
    void visitorsAndMembersCannotStripScrapePathTillOrWaxInAClaim() {
        for (Material target : TOOL_TARGETS) {
            for (UUID actor : List.of(VISITOR, MEMBER)) {
                EntityChangeBlockEvent event = new EntityChangeBlockEvent(player(actor), block(5, 64, 5, target, null), data());
                dispatch(event);
                assertTrue(event.isCancelled(), actor + " changed " + target + " in someone else's claim");
            }
        }
    }

    @Test
    void ownersManagersAndAnyoneInTheWildStillUseTheirTools() {
        for (Material target : TOOL_TARGETS) {
            for (UUID actor : List.of(OWNER, MANAGER)) {
                EntityChangeBlockEvent own = new EntityChangeBlockEvent(player(actor), block(5, 64, 5, target, null), data());
                dispatch(own);
                assertFalse(own.isCancelled(), actor + " on " + target + " in their own claim");
            }
            EntityChangeBlockEvent wild = new EntityChangeBlockEvent(player(VISITOR), block(17, 64, 5, target, null), data());
            dispatch(wild);
            assertFalse(wild.isCancelled(), target + " in unclaimed land");
            EntityChangeBlockEvent otherClaim = new EntityChangeBlockEvent(player(NEIGHBOUR), block(25, 64, 5, target, null), data());
            dispatch(otherClaim);
            assertFalse(otherClaim.isCancelled(), "the neighbour in their own claim");
        }
    }

    @Test
    void aVisitorsArrowOrThrownPotionCannotChangeClaimedBlocks() {
        Entity arrow = projectile(org.bukkit.entity.Arrow.class, player(VISITOR));
        Entity potion = projectile(org.bukkit.entity.ThrownPotion.class, player(VISITOR));
        Entity ownersArrow = projectile(org.bukkit.entity.Arrow.class, player(OWNER));
        Entity skeletonArrow = projectile(org.bukkit.entity.Arrow.class, entity(org.bukkit.entity.Skeleton.class));
        EntityChangeBlockEvent byArrow = new EntityChangeBlockEvent(arrow, block(5, 64, 5, Material.DECORATED_POT, null), data());
        EntityChangeBlockEvent byPotion = new EntityChangeBlockEvent(potion, block(5, 64, 5, Material.CAMPFIRE, null), data());
        EntityChangeBlockEvent byOwner = new EntityChangeBlockEvent(ownersArrow, block(5, 64, 5, Material.DECORATED_POT, null), data());
        EntityChangeBlockEvent bySkeleton = new EntityChangeBlockEvent(skeletonArrow, block(5, 64, 5, Material.CHORUS_FLOWER, null), data());

        dispatch(byArrow);
        dispatch(byPotion);
        dispatch(byOwner);
        dispatch(bySkeleton);

        assertTrue(byArrow.isCancelled(), "a visitor's arrow broke a claimed pot");
        assertTrue(byPotion.isCancelled(), "a visitor's splash potion put out a claimed campfire");
        assertFalse(byOwner.isCancelled(), "the owner's own arrow");
        assertFalse(bySkeleton.isCancelled(), "mob arrows stay vanilla");
    }

    @Test
    void shearingPumpkinsAndBeehivesNeedsBuild() {
        for (Material target : List.of(Material.PUMPKIN, Material.BEEHIVE, Material.BEE_NEST)) {
            for (UUID actor : List.of(VISITOR, MEMBER)) {
                PlayerShearBlockEvent event = shear(actor, block(5, 64, 5, target, null));
                dispatch(event);
                assertTrue(event.isCancelled(), actor + " sheared " + target);
            }
            for (UUID actor : List.of(OWNER, MANAGER)) {
                PlayerShearBlockEvent event = shear(actor, block(5, 64, 5, target, null));
                dispatch(event);
                assertFalse(event.isCancelled(), actor + " in their own claim");
            }
            PlayerShearBlockEvent wild = shear(VISITOR, block(17, 64, 5, target, null));
            dispatch(wild);
            assertFalse(wild.isCancelled(), target + " in unclaimed land");
        }
    }

    @Test
    void pickingBerriesIsUsingTheFarmMembersMayVisitorsMayNot() {
        for (Material target : List.of(Material.SWEET_BERRY_BUSH, Material.CAVE_VINES, Material.CAVE_VINES_PLANT)) {
            // Each path a pick goes through in Paper 26.3: the click, the harvest, and (glow berries) the block change.
            for (UUID actor : List.of(OWNER, MANAGER, MEMBER)) {
                PlayerInteractEvent click = click(actor, block(5, 64, 5, target, null), null);
                PlayerHarvestBlockEvent harvest = harvest(actor, block(5, 64, 5, target, null));
                EntityChangeBlockEvent change = new EntityChangeBlockEvent(player(actor), block(5, 64, 5, target, null), data());
                dispatch(click);
                dispatch(harvest);
                dispatch(change);
                assertNotEquals(Event.Result.DENY, click.useInteractedBlock(), actor + " clicks " + target);
                assertFalse(harvest.isCancelled(), actor + " picks " + target);
                assertFalse(change.isCancelled(), actor + " changes " + target);
            }
            PlayerInteractEvent click = click(VISITOR, block(5, 64, 5, target, null), null);
            PlayerHarvestBlockEvent harvest = harvest(VISITOR, block(5, 64, 5, target, null));
            EntityChangeBlockEvent change = new EntityChangeBlockEvent(player(VISITOR), block(5, 64, 5, target, null), data());
            dispatch(click);
            dispatch(harvest);
            dispatch(change);
            assertEquals(Event.Result.DENY, click.useInteractedBlock(), "a visitor clicks " + target);
            assertTrue(harvest.isCancelled(), "a visitor picked " + target);
            assertTrue(change.isCancelled(), "a visitor changed " + target);

            PlayerHarvestBlockEvent wild = harvest(VISITOR, block(17, 64, 5, target, null));
            dispatch(wild);
            assertFalse(wild.isCancelled(), "berries in unclaimed land");
        }
        assertEquals(ClaimAction.USE_BLOCK, ClaimProtectionListener.changeAction(Material.CAVE_VINES));
        assertEquals(ClaimAction.BUILD, ClaimProtectionListener.changeAction(Material.OAK_LOG));
    }

    @Test
    void tramplingIsSettledServerWideBeforeClaimProtectionWithoutAMessage() throws Exception {
        // The server registers both; Bukkit calls FarmlandTrampleListener (LOWEST) first, then claim
        // protection (LOW, ignoreCancelled) skips the already cancelled trample.
        java.lang.reflect.Method trample = com.ourserver.gamecore.world.FarmlandTrampleListener.class
                .getDeclaredMethod("onTrample", EntityChangeBlockEvent.class);
        trample.setAccessible(true);
        com.ourserver.gamecore.world.FarmlandTrampleListener farmland = new com.ourserver.gamecore.world.FarmlandTrampleListener();
        assertEquals(org.bukkit.event.EventPriority.LOWEST, trample.getAnnotation(EventHandler.class).priority());

        for (UUID actor : List.of(OWNER, MANAGER, MEMBER, VISITOR)) {
            List<Component> messages = new ArrayList<>();
            for (int x : new int[] {5, 17}) {
                EntityChangeBlockEvent step = new EntityChangeBlockEvent(talkingPlayer(actor, messages),
                        block(x, 64, 5, Material.FARMLAND, null), data(Material.DIRT));
                trample.invoke(farmland, step);
                dispatch(step);
                assertTrue(step.isCancelled(), actor + " trampled farmland at x " + x);
            }
            assertTrue(messages.isEmpty(), actor + " walking through a farm gets no claim message");
        }
    }

    @Test
    void tillingAndFarmingStillWorkForTheOwner() {
        EntityChangeBlockEvent till = new EntityChangeBlockEvent(player(OWNER), block(5, 64, 5, Material.DIRT, null), data(Material.FARMLAND));
        EntityChangeBlockEvent memberTill = new EntityChangeBlockEvent(player(MEMBER), block(5, 64, 5, Material.DIRT, null), data(Material.FARMLAND));
        EntityChangeBlockEvent villager = new EntityChangeBlockEvent(entity(Villager.class), block(5, 64, 5, Material.WHEAT, null), data(Material.AIR));
        BlockFertilizeEvent boneMeal = new BlockFertilizeEvent(block(5, 65, 5, Material.WHEAT, null), player(OWNER),
                new ArrayList<>(List.of(state(5, 65, 5))));

        dispatch(till);
        dispatch(memberTill);
        dispatch(villager);
        dispatch(boneMeal);

        assertFalse(till.isCancelled(), "the owner tills with a hoe");
        assertTrue(memberTill.isCancelled(), "tilling stays BUILD");
        assertFalse(villager.isCancelled(), "a villager harvests");
        assertFalse(boneMeal.isCancelled(), "the owner's bone meal");
    }

    @Test
    void rightClicksThatChangeABlockWithoutAnEventNeedBuild() {
        Map<Material, Material> uses = Map.of(Material.BEEHIVE, Material.GLASS_BOTTLE, Material.BEE_NEST, Material.GLASS_BOTTLE,
                Material.SPAWNER, Material.ZOMBIE_SPAWN_EGG, Material.TRIAL_SPAWNER, Material.ZOMBIE_SPAWN_EGG,
                Material.DRAGON_EGG, Material.STICK, Material.KELP, Material.SHEARS, Material.WEEPING_VINES, Material.SHEARS,
                Material.TWISTING_VINES, Material.SHEARS);
        uses.forEach((target, held) -> {
            for (UUID actor : List.of(VISITOR, MEMBER)) {
                PlayerInteractEvent click = click(actor, block(5, 64, 5, target, null), held);
                dispatch(click);
                assertEquals(Event.Result.DENY, click.useInteractedBlock(), actor + ": " + held + " on " + target);
            }
            for (UUID actor : List.of(OWNER, MANAGER)) {
                PlayerInteractEvent click = click(actor, block(5, 64, 5, target, null), held);
                dispatch(click);
                assertNotEquals(Event.Result.DENY, click.useInteractedBlock(), actor + ": " + held + " on " + target);
            }
            PlayerInteractEvent wild = click(VISITOR, block(17, 64, 5, target, null), held);
            dispatch(wild);
            assertNotEquals(Event.Result.DENY, wild.useInteractedBlock(), target + " in unclaimed land");
        });
    }

    @Test
    void redstoneDustCandlesAndCampfiresWorkLikeALever() {
        for (Material target : List.of(Material.REDSTONE_WIRE, Material.CANDLE, Material.RED_CANDLE, Material.CAMPFIRE,
                Material.SOUL_CAMPFIRE)) {
            PlayerInteractEvent visitor = click(VISITOR, block(5, 64, 5, target, null), null);
            PlayerInteractEvent member = click(MEMBER, block(5, 64, 5, target, null), null);
            dispatch(visitor);
            dispatch(member);
            assertEquals(Event.Result.DENY, visitor.useInteractedBlock(), "a visitor using " + target);
            assertNotEquals(Event.Result.DENY, member.useInteractedBlock(), "a member may use " + target + " like a lever");
        }
        assertEquals(ClaimAction.USE_BLOCK, ClaimProtectionListener.stateChange(Material.LIME_CANDLE));
        assertNull(ClaimProtectionListener.stateChange(Material.OAK_LOG), "logs are handled by the axe's own event");
    }

    @Test
    void aDragonEggCannotJumpOutOfItsClaim() {
        BlockFromToEvent out = new BlockFromToEvent(block(15, 64, 5, Material.DRAGON_EGG, null), block(17, 64, 5, Material.AIR, null));
        BlockFromToEvent inside = new BlockFromToEvent(block(5, 64, 5, Material.DRAGON_EGG, null), block(8, 64, 5, Material.AIR, null));
        BlockFromToEvent wild = new BlockFromToEvent(block(17, 64, 5, Material.DRAGON_EGG, null), block(18, 64, 5, Material.AIR, null));
        BlockFromToEvent waterOut = new BlockFromToEvent(block(15, 64, 5, Material.WATER, null), block(16, 64, 5, Material.AIR, null));

        dispatch(out);
        dispatch(inside);
        dispatch(wild);
        dispatch(waterOut);

        assertTrue(out.isCancelled(), "the egg would leave the claim");
        assertFalse(inside.isCancelled(), "the egg moving within its claim");
        assertFalse(wild.isCancelled(), "an egg in unclaimed land");
        assertFalse(waterOut.isCancelled(), "water may still flow out of a claim");
    }

    @Test
    void holdingAToolDoesNotStopChestsOrCommandSigns() {
        for (Material held : Arrays.asList(null, Material.IRON_AXE, Material.IRON_SHOVEL, Material.IRON_HOE, Material.HONEYCOMB,
                Material.SHEARS)) {
            PlayerInteractEvent memberChest = click(MEMBER, chest(5, 5), held);
            PlayerInteractEvent visitorChest = click(VISITOR, chest(5, 5), held);
            PlayerInteractEvent visitorCommandSign = signClick(VISITOR, 5, 5, true, held);
            dispatch(memberChest);
            dispatch(visitorChest);
            dispatch(visitorCommandSign);
            assertNotEquals(Event.Result.DENY, memberChest.useInteractedBlock(), "a member opens a chest holding " + held);
            assertNotEquals(Event.Result.DENY, memberChest.useItemInHand(), "the item itself is not refused");
            assertEquals(Event.Result.DENY, visitorChest.useInteractedBlock(), "visitors still cannot open chests");
            assertNotEquals(Event.Result.DENY, visitorCommandSign.useInteractedBlock(), "command signs holding " + held);
        }
    }

    // =====================================================================================
    // Existing features a member and the owner rely on, unchanged by C1-C4.

    @Test
    void doorsTrapdoorsGatesButtonsAndLeversStayUseBlock() {
        for (Material target : List.of(Material.OAK_DOOR, Material.IRON_DOOR, Material.SPRUCE_TRAPDOOR, Material.OAK_FENCE_GATE,
                Material.STONE_BUTTON, Material.LEVER, Material.REPEATER, Material.RED_BED)) {
            for (Material held : Arrays.asList(null, Material.IRON_AXE, Material.IRON_HOE, Material.HONEYCOMB)) {
                for (UUID actor : List.of(OWNER, MANAGER, MEMBER)) {
                    PlayerInteractEvent use = click(actor, block(5, 64, 5, target, null), held);
                    dispatch(use);
                    assertNotEquals(Event.Result.DENY, use.useInteractedBlock(), actor + " uses " + target + " holding " + held);
                    assertNotEquals(Event.Result.DENY, use.useItemInHand(), "the item is never refused for using a block");
                }
                PlayerInteractEvent visitor = click(VISITOR, block(5, 64, 5, target, null), held);
                dispatch(visitor);
                assertEquals(Event.Result.DENY, visitor.useInteractedBlock(), "a visitor uses " + target);
            }
        }
    }

    @Test
    void chestsAndTheCrafterStayOpenContainer() {
        for (Block container : List.of(chest(5, 5), crafter(6, 5))) {
            for (UUID actor : List.of(OWNER, MANAGER, MEMBER)) {
                PlayerInteractEvent open = click(actor, container, Material.IRON_AXE);
                dispatch(open);
                assertNotEquals(Event.Result.DENY, open.useInteractedBlock(), actor + " opens " + container.getType());
            }
            PlayerInteractEvent visitor = click(VISITOR, container, null);
            dispatch(visitor);
            assertEquals(Event.Result.DENY, visitor.useInteractedBlock(), "a visitor opens " + container.getType());
        }
    }

    @Test
    void hoppersAndCraftersMoveItemsInsideAClaimButNotOutOfIt() {
        InventoryMoveItemEvent inside = move(inventory(5, 64, 5), inventory(5, 63, 5));
        InventoryMoveItemEvent intoCrafter = move(inventory(5, 64, 5), inventory(6, 64, 5));
        InventoryMoveItemEvent wild = move(inventory(17, 64, 5), inventory(17, 63, 5));
        InventoryMoveItemEvent into = move(inventory(16, 64, 5), inventory(15, 64, 5));
        InventoryMoveItemEvent outOf = move(inventory(15, 64, 5), inventory(16, 64, 5));

        dispatch(inside);
        dispatch(intoCrafter);
        dispatch(wild);
        dispatch(into);
        dispatch(outOf);

        assertFalse(inside.isCancelled(), "a hopper chain inside the claim");
        assertFalse(intoCrafter.isCancelled(), "a hopper feeding a Crafter in the claim");
        assertFalse(wild.isCancelled(), "hoppers in unclaimed land");
        assertFalse(into.isCancelled(), "items pushed into a claim (unchanged)");
        assertTrue(outOf.isCancelled(), "items taken out of a claim from outside (unchanged)");
    }

    @Test
    void theTagStandInMatchesWhatTheServerSees() {
        assertTrue(usableByName(Material.CRIMSON_DOOR));
        assertTrue(usableByName(Material.WARPED_FENCE_GATE));
        assertTrue(usableByName(Material.POLISHED_BLACKSTONE_BUTTON));
        assertFalse(usableByName(Material.STRAW_BED), "not in the beds tag");
        assertFalse(usableByName(Material.OAK_LOG));
    }

    // =====================================================================================
    // Protections that already held, unchanged by this fix.

    @Test
    void fluidsDoNotFlowIntoAClaimFromOutside() {
        BlockFromToEvent in = new BlockFromToEvent(block(16, 64, 5, Material.LAVA, null), block(15, 64, 5, Material.AIR, null));
        BlockFromToEvent out = new BlockFromToEvent(block(15, 64, 5, Material.WATER, null), block(16, 64, 5, Material.AIR, null));

        dispatch(in);
        dispatch(out);

        assertTrue(in.isCancelled(), "lava flowing in");
        assertFalse(out.isCancelled(), "water flowing out of a claim is vanilla");
    }

    @Test
    void pistonsOutsideAClaimCannotPushIntoIt() {
        Block piston = block(17, 64, 5, Material.PISTON, null);
        BlockPistonExtendEvent push = new BlockPistonExtendEvent(piston,
                List.of(block(16, 64, 5, Material.STONE, null)), BlockFace.WEST);
        BlockPistonExtendEvent inside = new BlockPistonExtendEvent(block(5, 64, 5, Material.PISTON, null),
                List.of(block(6, 64, 5, Material.STONE, null)), BlockFace.EAST);

        dispatch(push);
        dispatch(inside);

        assertTrue(push.isCancelled(), "a block pushed across the edge");
        assertFalse(inside.isCancelled(), "a piston door inside the owner's claim");
    }

    // --- dispatch like Bukkit, without a server

    private void dispatch(Event event) {
        List<Method> handlers = new ArrayList<>();
        for (Method method : ClaimProtectionListener.class.getDeclaredMethods()) {
            if (method.isAnnotationPresent(EventHandler.class) && method.getParameterCount() == 1
                    && method.getParameterTypes()[0].isAssignableFrom(event.getClass())) {
                handlers.add(method);
            }
        }
        handlers.sort(Comparator.comparingInt(method -> method.getAnnotation(EventHandler.class).priority().getSlot()));
        for (Method method : handlers) {
            if (method.getAnnotation(EventHandler.class).ignoreCancelled()
                    && event instanceof Cancellable cancellable && cancellable.isCancelled()) {
                continue;
            }
            try {
                method.setAccessible(true);
                method.invoke(listener, event);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(method.getName() + " failed", e);
            }
        }
    }

    // --- fakes

    private static final World WORLD = proxy(World.class, (name, args) -> switch (name) {
        case "getUID" -> WORLD_ID;
        case "getName" -> "world";
        default -> null;
    });

    private static Block block(int x, int y, int z, Material type, BlockFace facing) {
        return block(x, y, z, type, facing, null);
    }

    private static Block block(int x, int y, int z, Material type, BlockFace facing, BlockState state) {
        BlockData data = facing == null ? data()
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
                    yield block(x + face.getModX(), y + face.getModY(), z + face.getModZ(), Material.AIR, null);
                }
                yield null;
            }
            default -> null;
        });
    }

    private static BlockState state(int x, int y, int z) {
        Block block = block(x, y, z, Material.GRASS_BLOCK, null);
        return proxy(BlockState.class, (name, args) -> switch (name) {
            case "getBlock" -> block;
            case "getWorld" -> WORLD;
            case "getX" -> x;
            case "getY" -> y;
            case "getZ" -> z;
            default -> null;
        });
    }

    private static Sign sign(int x, int z, boolean waxed) {
        Block[] holder = new Block[1];
        Sign sign = proxy(Sign.class, (name, args) -> switch (name) {
            case "isWaxed" -> waxed;
            case "getBlock" -> holder[0];
            default -> null;
        });
        holder[0] = block(x, 64, z, Material.OAK_SIGN, null, sign);
        return sign;
    }

    private static BlockData data() {
        return proxy(BlockData.class, (name, args) -> null);
    }

    private static Player player(UUID id) {
        return proxy(Player.class, (name, args) -> switch (name) {
            case "getUniqueId" -> id;
            case "getName" -> "player-" + id.toString().substring(0, 4);
            default -> null;
        });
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

    private static <T extends Entity> T entity(Class<T> type) {
        return proxy(type, (name, args) -> switch (name) {
            case "getUniqueId" -> UUID.randomUUID();
            case "getWorld" -> WORLD;
            default -> null;
        });
    }

    private static SignChangeEvent signText(UUID actor, int x, int z) {
        List<Component> lines = new ArrayList<>(Arrays.asList(Component.text("griefed"), Component.empty(),
                Component.empty(), Component.empty()));
        return new SignChangeEvent(sign(x, z, false).getBlock(), player(actor), lines, Side.FRONT);
    }

    private static PlayerOpenSignEvent signOpen(UUID actor, int x, int z, boolean waxed) {
        return new PlayerOpenSignEvent(player(actor), sign(x, z, waxed), Side.FRONT, PlayerOpenSignEvent.Cause.INTERACT);
    }

    private static PlayerInteractEvent signClick(UUID actor, int x, int z, boolean waxed, Material held) {
        return new PlayerInteractEvent(player(actor), Action.RIGHT_CLICK_BLOCK, held == null ? null : item(held),
                sign(x, z, waxed).getBlock(), BlockFace.NORTH, EquipmentSlot.HAND);
    }

    private static PlayerInteractEvent click(UUID actor, Block block, Material held) {
        return new PlayerInteractEvent(player(actor), Action.RIGHT_CLICK_BLOCK, held == null ? null : item(held),
                block, BlockFace.NORTH, EquipmentSlot.HAND);
    }

    private static Player talkingPlayer(UUID id, List<Component> messages) {
        return proxy(Player.class, (name, args) -> {
            if (name.equals("getUniqueId")) {
                return id;
            }
            if (name.equals("sendMessage") && args.length == 1 && args[0] instanceof Component message) {
                messages.add(message);
            }
            return null;
        });
    }

    private static PlayerHarvestBlockEvent harvest(UUID actor, Block block) {
        return new PlayerHarvestBlockEvent(player(actor), block, EquipmentSlot.HAND, new ArrayList<>());
    }

    private static BlockData data(Material to) {
        return proxy(BlockData.class, (name, args) -> name.equals("getMaterial") ? to : null);
    }

    private static Block crafter(int x, int z) {
        org.bukkit.block.Crafter state = proxy(org.bukkit.block.Crafter.class, (name, args) -> null);
        return block(x, 64, z, Material.CRAFTER, null, state);
    }

    private static org.bukkit.inventory.Inventory inventory(int x, int y, int z) {
        return proxy(org.bukkit.inventory.Inventory.class, (name, args) -> name.equals("getLocation")
                ? new Location(WORLD, x, y, z) : null);
    }

    private static InventoryMoveItemEvent move(org.bukkit.inventory.Inventory from, org.bukkit.inventory.Inventory to) {
        return new InventoryMoveItemEvent(from, item(Material.BONE_MEAL), to, true);
    }

    private static PlayerShearBlockEvent shear(UUID actor, Block block) {
        return new PlayerShearBlockEvent(player(actor), block, item(Material.SHEARS), EquipmentSlot.HAND, new ArrayList<>());
    }

    private static Block chest(int x, int z) {
        org.bukkit.block.Chest state = proxy(org.bukkit.block.Chest.class, (name, args) -> null);
        return block(x, 64, z, Material.CHEST, null, state);
    }

    private static <T extends org.bukkit.entity.Projectile> T projectile(Class<T> type, Object shooter) {
        return proxy(type, (name, args) -> switch (name) {
            case "getShooter" -> shooter;
            case "getUniqueId" -> UUID.randomUUID();
            case "getWorld" -> WORLD;
            default -> null;
        });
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
