package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.claims.ClaimRole;
import org.bukkit.ExplosionResult;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Wither;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.ourserver.gamecore.terminal.TerminalCommand.Change.OPERATE;
import static com.ourserver.gamecore.terminal.TerminalCommand.Change.OWNER;
import static com.ourserver.gamecore.terminal.TerminalCommand.Change.RECIPIENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PR 0 of Claim Settings: Auto-Sell Terminal access on main b437c84, pinned before Claim Settings.
 *
 * <ul>
 *   <li>Opening its stock and breaking it are claim protection's container and build checks
 *       (pinned in ClaimPermissionBaselineTest): Owner, Manager and Member open, only Owner and
 *       Manager break, Visitors do neither.</li>
 *   <li>{@code /terminal} commands are role-based: Owner and Manager operate it, only the Owner
 *       changes who is paid or who it is registered to (here).</li>
 *   <li>Nothing but a player breaks or empties it: explosions of any kind, fire, mobs changing
 *       blocks and hoppers pulling items out leave it alone, in a claim or not (here).</li>
 * </ul>
 */
class TerminalAccessBaselineTest {

    private record Expected(Optional<ClaimRole> role, boolean operates, boolean redirectsPayout, boolean transfers) {
    }

    // registeredOwnerOrAdmin is true in every row: inside a claim the claim role decides, even for them.
    private static final List<Expected> IN_CLAIM = List.of(
            new Expected(Optional.of(ClaimRole.OWNER), true, true, true),
            new Expected(Optional.of(ClaimRole.MANAGER), true, false, false),
            new Expected(Optional.of(ClaimRole.MEMBER), false, false, false),
            new Expected(Optional.of(ClaimRole.VISITOR), false, false, false));

    @Test
    void terminalCommandsFollowTheClaimRole() {
        for (Expected row : IN_CLAIM) {
            for (boolean registeredOwnerOrAdmin : new boolean[] {false, true}) {
                String who = row.role().orElseThrow() + (registeredOwnerOrAdmin ? " (registered owner or admin)" : "");
                assertEquals(row.operates(), TerminalCommand.mayChange(row.role(), registeredOwnerOrAdmin, OPERATE), who + " operates");
                assertEquals(row.redirectsPayout(), TerminalCommand.mayChange(row.role(), registeredOwnerOrAdmin, RECIPIENT),
                        who + " changes the payout");
                assertEquals(row.transfers(), TerminalCommand.mayChange(row.role(), registeredOwnerOrAdmin, OWNER),
                        who + " transfers registration");
            }
        }
    }

    @Test
    void outsideClaimsTheRegisteredOwnerOrAnAdminOperatesButNobodyTransfers() {
        assertTrue(TerminalCommand.mayChange(Optional.empty(), true, OPERATE));
        assertTrue(TerminalCommand.mayChange(Optional.empty(), true, RECIPIENT));
        assertFalse(TerminalCommand.mayChange(Optional.empty(), true, OWNER));
        assertFalse(TerminalCommand.mayChange(Optional.empty(), false, OPERATE));
        assertFalse(TerminalCommand.mayChange(Optional.empty(), false, RECIPIENT));
    }

    // --- the terminal block itself

    private final TerminalBlocks blocks = new TerminalBlocks(plugin());
    private final TerminalProtectionListener protection = new TerminalProtectionListener(blocks);

    @Test
    void noExplosionBreaksATerminalButPlainBarrelsStillExplode() {
        for (int x : new int[] {5, 500}) { // the listener does not look at claims
            Block terminal = barrel(x, true);
            Block plain = barrel(x + 1, false);
            Block stone = block(x + 2, Material.STONE, null);
            for (Entity source : List.of(entity(Creeper.class), entity(Wither.class),
                    entity(org.bukkit.entity.TNTPrimed.class))) {
                EntityExplodeEvent blast = new EntityExplodeEvent(source, new Location(WORLD, x, 64, 5),
                        new ArrayList<>(List.of(terminal, plain, stone)), 1f, ExplosionResult.DESTROY);
                protection.onEntityExplode(blast);
                assertEquals(List.of(plain, stone), blast.blockList(), source + " at x " + x);
            }
            BlockExplodeEvent bed = new BlockExplodeEvent(stone, null, new ArrayList<>(List.of(terminal, plain)), 1f,
                    ExplosionResult.DESTROY);
            protection.onBlockExplode(bed);
            assertEquals(List.of(plain), bed.blockList(), "a bed blast at x " + x);
        }
    }

    @Test
    void fireAndMobsCannotRemoveATerminal() {
        BlockBurnEvent burn = new BlockBurnEvent(barrel(5, true), null);
        EntityChangeBlockEvent wither = new EntityChangeBlockEvent(entity(Wither.class), barrel(5, true), data());
        BlockBurnEvent plainBurn = new BlockBurnEvent(barrel(6, false), null);

        protection.onBurn(burn);
        protection.onEntityChangeBlock(wither);
        protection.onBurn(plainBurn);

        assertTrue(burn.isCancelled(), "fire");
        assertTrue(wither.isCancelled(), "a wither");
        assertFalse(plainBurn.isCancelled(), "a plain barrel still burns");
    }

    @Test
    void hoppersFillATerminalButNeverEmptyIt() {
        Inventory terminal = inventoryOf(barrel(5, true));
        Inventory hopper = inventoryOf(barrel(5, false));

        InventoryMoveItemEvent out = new InventoryMoveItemEvent(terminal, item(), hopper, true);
        InventoryMoveItemEvent in = new InventoryMoveItemEvent(hopper, item(), terminal, false);
        protection.onMoveItem(out);
        protection.onMoveItem(in);

        assertTrue(out.isCancelled(), "a hopper pulling stock out");
        assertFalse(in.isCancelled(), "a hopper feeding stock in");
    }

    @Test
    void aPlayerBreakingAnUnreservedTerminalIsLeftToClaimProtection() {
        BlockBreakEvent breaking = new BlockBreakEvent(barrel(5, true), proxy(Player.class, (name, args) -> null));
        protection.onBreak(breaking);
        assertFalse(breaking.isCancelled(), "the build check in ClaimProtectionListener decides who may break it");
    }

    // --- fakes

    private static final World WORLD = proxy(World.class, (name, args) -> switch (name) {
        case "getUID" -> UUID.fromString("00000000-0000-4000-8000-0000000000cc");
        case "getName" -> "world";
        default -> null;
    });

    private static Plugin plugin() {
        return proxy(Plugin.class, (name, args) -> switch (name) {
            case "getName" -> "GameCore";
            case "namespace" -> "gamecore"; // what NamespacedKey(Plugin, String) reads
            default -> null;
        });
    }

    /** A barrel; a terminal carries a placed terminal's stored fields, keyed like TerminalBlocks writes them. */
    private static Block barrel(int x, boolean terminal) {
        Map<String, String> stored = terminal ? TerminalBlockData.placedBy(UUID.randomUUID(), 1_000L).encode() : Map.of();
        PersistentDataContainer pdc = proxy(PersistentDataContainer.class, (name, args) -> switch (name) {
            case "get" -> stored.get(((NamespacedKey) args[0]).getKey());
            default -> null; // has(...) is false: never reserved for a sale
        });
        Barrel[] state = new Barrel[1];
        Block block = block(x, Material.BARREL, () -> state[0]);
        state[0] = proxy(Barrel.class, (name, args) -> switch (name) {
            case "getPersistentDataContainer" -> pdc;
            case "getBlock" -> block;
            case "getLocation" -> new Location(WORLD, x, 64, 5);
            default -> null;
        });
        return block;
    }

    private static Block block(int x, Material type, java.util.function.Supplier<Object> state) {
        return proxy(Block.class, (name, args) -> switch (name) {
            case "getWorld" -> WORLD;
            case "getX" -> x;
            case "getY" -> 64;
            case "getZ" -> 5;
            case "getType" -> type;
            case "getState" -> state == null ? null : state.get();
            case "getLocation" -> new Location(WORLD, x, 64, 5);
            default -> null;
        });
    }

    private static Inventory inventoryOf(Block barrel) {
        Object holder = barrel.getState(false);
        return proxy(Inventory.class, (name, args) -> switch (name) {
            case "getHolder" -> holder;
            case "getLocation" -> barrel.getLocation();
            default -> null;
        });
    }

    private static BlockData data() {
        return proxy(BlockData.class, (name, args) -> null);
    }

    private static <T extends Entity> T entity(Class<T> type) {
        return proxy(type, (name, args) -> switch (name) {
            case "getUniqueId" -> UUID.randomUUID();
            case "getWorld" -> WORLD;
            default -> null;
        });
    }

    private static ItemStack item() {
        return new ItemStack() {
            @Override
            public Material getType() {
                return Material.BONE_MEAL;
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
