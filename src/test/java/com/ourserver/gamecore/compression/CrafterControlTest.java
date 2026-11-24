package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.compression.CrafterControl.Button;
import com.ourserver.gamecore.compression.CrafterControl.OutputState;
import com.ourserver.gamecore.compression.CrafterControl.Readiness;
import com.ourserver.gamecore.compression.CrafterControl.Route;
import com.ourserver.gamecore.compression.CrafterControl.Snapshot;
import com.ourserver.gamecore.compression.CrafterControl.Toggle;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrafterControlTest {

    private static final UUID WORLD = UUID.randomUUID();
    private static final CrafterCraftQueue.Position AT = new CrafterCraftQueue.Position(WORLD, 20, 64, 36);

    // --- opening

    @Test
    void onlyAPlainRightClickOnACrafterOpensTheMenu() {
        assertEquals(Route.MENU, CrafterControl.route(true, true, false, true, false));
        assertEquals(Route.VANILLA, CrafterControl.route(true, true, true, true, false), "sneaking keeps vanilla");
        assertEquals(Route.VANILLA, CrafterControl.route(true, false, false, true, false), "not a crafter");
        assertEquals(Route.VANILLA, CrafterControl.route(false, true, false, true, false), "left click or physical");
        assertEquals(Route.VANILLA, CrafterControl.route(true, true, false, true, true), "claim protection refused it");
        assertEquals(Route.SWALLOW, CrafterControl.route(true, true, false, false, false), "off-hand half");
        assertEquals(Route.VANILLA, CrafterControl.route(true, true, true, false, false));
    }

    // --- buttons

    @Test
    void onlyAPlainClickOnTheTwoButtonsDoesAnything() {
        for (ClickType click : ClickType.values()) {
            for (int raw = -999; raw < 63; raw = raw == -999 ? -1 : raw + 1) {
                Button button = CrafterControl.button(raw, click);
                boolean plain = click == ClickType.LEFT || click == ClickType.RIGHT;
                Button expected = !plain ? Button.NONE
                        : raw == CrafterControl.TOGGLE_SLOT ? Button.TOGGLE
                        : raw == CrafterControl.OPEN_SLOT ? Button.OPEN : Button.NONE;
                assertEquals(expected, button, click + " at " + raw);
            }
        }
    }

    // --- the switch

    @Test
    void theSwitchFollowsTheRightsAndTheMarker() {
        assertEquals(Toggle.TURN_ON, CrafterControl.toggle(true, false, true, false));
        assertEquals(Toggle.TURN_OFF, CrafterControl.toggle(true, false, true, true));
        assertEquals(Toggle.TURN_OFF, CrafterControl.toggle(true, false, false, true), "off works with the claim gone");
        assertEquals(Toggle.NO_CLAIM, CrafterControl.toggle(true, false, false, false));
        assertEquals(Toggle.DENIED, CrafterControl.toggle(false, false, true, false), "member or visitor");
        assertEquals(Toggle.DENIED, CrafterControl.toggle(false, true, true, true));
        assertEquals(Toggle.PENDING, CrafterControl.toggle(true, true, true, true), "an unconfirmed craft locks off");
        assertEquals(Toggle.PENDING, CrafterControl.toggle(true, true, true, false), "and on");
    }

    // --- the status

    private static Snapshot snapshot(boolean mode, boolean claimHere, boolean applies, boolean pending, int boneMeal,
                                     boolean ready, OutputState output, boolean mayChange) {
        return new Snapshot(mode, claimHere, applies, pending, pending ? "1a2b3c4d" : "", boneMeal, 576, ready, output,
                "chest north 1 2 3", mayChange);
    }

    @Test
    void theStatusNamesWhatKeepsTheNextPulseFromCompressing() {
        assertEquals(Readiness.MODE_OFF, CrafterControl.readiness(snapshot(false, true, false, false, 576, true, OutputState.ROOM, true)));
        assertEquals(Readiness.PENDING, CrafterControl.readiness(snapshot(true, true, true, true, 576, true, OutputState.ROOM, true)));
        assertEquals(Readiness.CLAIM_PAUSED, CrafterControl.readiness(snapshot(true, true, false, false, 576, true, OutputState.ROOM, true)));
        assertEquals(Readiness.NEEDS_BONE_MEAL, CrafterControl.readiness(snapshot(true, true, true, false, 575, false, OutputState.ROOM, true)));
        assertEquals(Readiness.OUTPUT_FULL, CrafterControl.readiness(snapshot(true, true, true, false, 576, true, OutputState.FULL, true)));
        assertEquals(Readiness.OUTPUT_BLOCKED, CrafterControl.readiness(snapshot(true, true, true, false, 576, true, OutputState.BLOCKED, true)));
        assertEquals(Readiness.READY, CrafterControl.readiness(snapshot(true, true, true, false, 576, true, OutputState.ROOM, true)));
    }

    @Test
    void theStatusShowsModeCountReadinessClaimAndAnyWarning() {
        List<String> ready = CrafterControl.statusLore(snapshot(true, true, true, false, 576, true, OutputState.ROOM, true));
        assertEquals("Mode: ON", ready.get(0));
        assertEquals("Bone Meal: 576 / 576", ready.get(1));
        assertEquals("Ready: Yes (next redstone pulse)", ready.get(2));
        assertEquals("Claim: Active", ready.get(3));
        assertEquals("Output: chest north 1 2 3", ready.get(4));
        assertEquals(5, ready.size(), "no warning");

        List<String> pending = CrafterControl.statusLore(snapshot(true, true, true, true, 0, false, OutputState.ROOM, true));
        assertTrue(pending.stream().anyMatch(line -> line.startsWith("WARNING: unconfirmed craft 1a2b3c4d")));
        assertTrue(pending.stream().anyMatch(line -> line.contains("/crafter compress resolve 1a2b3c4d")));

        List<String> off = CrafterControl.statusLore(snapshot(false, false, false, false, 120, false, OutputState.ROOM, false));
        assertEquals("Mode: OFF", off.get(0));
        assertEquals("Bone Meal: 120 / 576", off.get(1));
        assertEquals("Claim: None here", off.get(3));
        assertEquals("Claim: Different claim (mode paused)",
                CrafterControl.statusLore(snapshot(true, true, false, false, 0, false, OutputState.ROOM, true)).get(3));
        assertEquals("Claim: None here (mode paused)",
                CrafterControl.statusLore(snapshot(true, false, false, false, 0, false, OutputState.ROOM, true)).get(3));
    }

    @Test
    void theSwitchShowsOnOrOffAndWhyItMayBeLocked() {
        Snapshot on = snapshot(true, true, true, false, 0, false, OutputState.ROOM, true);
        assertEquals("Compression: ON", CrafterControl.toggleName(on));
        assertTrue(CrafterControl.toggleLore(on).contains("Click to turn off."));
        Snapshot off = snapshot(false, true, false, false, 0, false, OutputState.ROOM, true);
        assertEquals("Compression: OFF", CrafterControl.toggleName(off));
        assertTrue(CrafterControl.toggleLore(off).contains("Click to turn on."));
        assertTrue(CrafterControl.toggleLore(snapshot(false, true, false, false, 0, false, OutputState.ROOM, false))
                .contains("Only the claim owner, a manager or an admin"));
        assertTrue(CrafterControl.toggleLore(snapshot(true, true, true, true, 0, false, OutputState.ROOM, true))
                .contains("Locked: an unconfirmed craft needs an admin."));
        assertTrue(CrafterControl.toggleLore(snapshot(false, false, false, false, 0, false, OutputState.ROOM, true))
                .contains("Needs an active claim to turn on."));
    }

    // --- open menus

    @Test
    void openMenusAreTrackedPerPlayerAndPerCrafter() {
        CrafterMenus menus = new CrafterMenus();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        CrafterControlMenu a = menu(AT, alice);
        CrafterControlMenu b = menu(AT, bob);
        CrafterControlMenu elsewhere = menu(new CrafterCraftQueue.Position(WORLD, 100, 64, 36), UUID.randomUUID());
        menus.opened(a);
        menus.opened(b);
        menus.opened(elsewhere);

        assertEquals(List.of(a, b), menus.at(AT), "two players on one Crafter: both are refreshed after a change");
        assertEquals(List.of(a, b), menus.inChunk(WORLD, 1, 2));
        assertEquals(List.of(elsewhere), menus.inChunk(WORLD, 6, 2));

        CrafterControlMenu again = menu(AT, alice);
        menus.opened(again);
        menus.closed(a); // the old one's close event arrives late
        assertEquals(List.of(again, b), menus.at(AT), "a stale close does not drop the new menu");
        menus.closed(again);
        menus.closed(b);
        assertEquals(1, menus.size());
    }

    // --- the listener

    /** Records what the listener asked for. */
    private static final class Recorder implements CrafterControlListener.Actions {
        final List<String> calls = new ArrayList<>();

        @Override
        public void open(Player player, Block crafter) {
            calls.add("open");
        }

        @Override
        public void toggle(Player player, CrafterControlMenu menu) {
            calls.add("toggle");
        }

        @Override
        public void openCrafter(Player player, CrafterControlMenu menu) {
            calls.add("openCrafter");
        }

        @Override
        public void closeAt(CrafterCraftQueue.Position crafter) {
            calls.add("closeAt " + crafter.x());
        }

        @Override
        public void closeInChunk(UUID world, int chunkX, int chunkZ) {
            calls.add("closeInChunk");
        }
    }

    private final Recorder actions = new Recorder();
    private final CrafterMenus menus = new CrafterMenus();
    private int tick = 100;
    private final CrafterControlListener listener = new CrafterControlListener(menus, actions, () -> tick);

    @Test
    void everyClickOnTheMenuOrBelowItIsCancelledAndOnlyButtonsAct() {
        CrafterControlMenu menu = menu(AT, UUID.randomUUID());
        Inventory bottom = inventory(null);
        InventoryView view = view(menu.getInventory(), bottom);
        for (ClickType click : ClickType.values()) {
            for (InventoryAction action : InventoryAction.values()) {
                for (int raw : new int[] {0, CrafterControl.TOGGLE_SLOT, CrafterControl.STATUS_SLOT, CrafterControl.OPEN_SLOT, 26, 27, 40, 62}) {
                    actions.calls.clear();
                    InventoryClickEvent event = click == ClickType.NUMBER_KEY
                            ? new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, raw, click, action, 3)
                            : new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, raw, click, action);

                    listener.onClick(event);
                    assertTrue(event.isCancelled(), click + " " + action + " at " + raw);
                    event.setCancelled(false); // another plugin uncancels it
                    listener.onClickLast(event);
                    assertTrue(event.isCancelled(), "cancelled again last");

                    Button button = CrafterControl.button(raw, click);
                    List<String> expected = switch (button) {
                        case TOGGLE -> List.of("toggle");
                        case OPEN -> List.of("openCrafter");
                        case NONE -> List.of();
                    };
                    assertEquals(expected, actions.calls, click + " " + action + " at " + raw);
                }
            }
        }
    }

    @Test
    void dragsOverTheMenuAreCancelled() {
        CrafterControlMenu menu = menu(AT, UUID.randomUUID());
        InventoryView view = view(menu.getInventory(), inventory(null));
        InventoryDragEvent event = new InventoryDragEvent(view, null, null, false, Map.of());

        listener.onDrag(event);
        assertTrue(event.isCancelled());
        event.setCancelled(false);
        listener.onDragLast(event);
        assertTrue(event.isCancelled());
    }

    @Test
    void otherInventoriesAreLeftAlone() {
        InventoryView view = view(inventory(null), inventory(null));
        InventoryClickEvent click = new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, 4, ClickType.LEFT,
                InventoryAction.PICKUP_ALL);
        listener.onClick(click);
        listener.onClickLast(click);
        assertFalse(click.isCancelled(), "the real Crafter window works as usual");

        InventoryDragEvent drag = new InventoryDragEvent(view, null, null, false, Map.of());
        listener.onDrag(drag);
        assertFalse(drag.isCancelled());
        assertTrue(actions.calls.isEmpty());
    }

    @Test
    void aPlainRightClickOpensTheMenuInsteadOfTheCrafter() {
        UUID id = UUID.randomUUID();
        PlayerInteractEvent main = interact(id, false, Material.CRAFTER, EquipmentSlot.HAND);

        listener.onInteract(main);

        assertEquals(Event.Result.DENY, main.useInteractedBlock(), "vanilla does not open it too");
        assertEquals(Event.Result.DENY, main.useItemInHand(), "nothing is placed or used");
        assertEquals(List.of("open"), actions.calls);

        PlayerInteractEvent off = interact(id, false, Material.CRAFTER, EquipmentSlot.OFF_HAND);
        listener.onInteract(off);
        assertEquals(Event.Result.DENY, off.useInteractedBlock());
        assertEquals(Event.Result.DENY, off.useItemInHand(), "the off-hand half of that click places nothing");
        assertEquals(List.of("open"), actions.calls, "one menu");
    }

    @Test
    void sneakingOtherBlocksAndRefusedClicksStayVanilla() {
        UUID id = UUID.randomUUID();
        PlayerInteractEvent sneaking = interact(id, true, Material.CRAFTER, EquipmentSlot.HAND);
        listener.onInteract(sneaking);
        assertNotEquals(Event.Result.DENY, sneaking.useInteractedBlock());
        assertNotEquals(Event.Result.DENY, sneaking.useItemInHand(), "placing a block against it still works");

        PlayerInteractEvent chest = interact(id, false, Material.CHEST, EquipmentSlot.HAND);
        listener.onInteract(chest);
        assertNotEquals(Event.Result.DENY, chest.useInteractedBlock());

        PlayerInteractEvent refused = interact(id, false, Material.CRAFTER, EquipmentSlot.HAND);
        refused.setUseInteractedBlock(Event.Result.DENY); // claim protection, at LOW
        listener.onInteract(refused);
        assertNotEquals(Event.Result.DENY, refused.useItemInHand());

        tick++;
        PlayerInteractEvent offAlone = interact(id, false, Material.CRAFTER, EquipmentSlot.OFF_HAND);
        listener.onInteract(offAlone);
        assertNotEquals(Event.Result.DENY, offAlone.useItemInHand(), "an off-hand click with no menu is not ours");
        assertTrue(actions.calls.isEmpty());
    }

    @Test
    void closingBreakingAndUnloadingCloseMenus() {
        CrafterControlMenu menu = menu(AT, UUID.randomUUID());
        menus.opened(menu);
        listener.onClose(new InventoryCloseEvent(view(menu.getInventory(), inventory(null))));
        assertEquals(0, menus.size());

        listener.onBreak(new BlockBreakEvent(block(Material.CRAFTER, AT.x()), null));
        listener.onBreak(new BlockBreakEvent(block(Material.STONE, 5), null));
        assertEquals(List.of("closeAt " + AT.x()), actions.calls, "only a Crafter closes menus");
    }

    @Test
    void theHandlersRunInTheRightOrder() throws Exception {
        assertEquals(EventPriority.HIGH, handler("onInteract", PlayerInteractEvent.class).priority(),
                "after claim protection at LOW");
        assertEquals(EventPriority.LOWEST, handler("onClick", InventoryClickEvent.class).priority());
        assertEquals(EventPriority.HIGHEST, handler("onClickLast", InventoryClickEvent.class).priority());
        assertEquals(EventPriority.LOWEST, handler("onDrag", InventoryDragEvent.class).priority());
        assertEquals(EventPriority.HIGHEST, handler("onDragLast", InventoryDragEvent.class).priority());
        assertTrue(handler("onBreak", BlockBreakEvent.class).ignoreCancelled(), "a cancelled break leaves the menu open");
    }

    // --- fakes

    private static EventHandler handler(String name, Class<?> event) throws NoSuchMethodException {
        Method method = CrafterControlListener.class.getDeclaredMethod(name, event);
        return method.getAnnotation(EventHandler.class);
    }

    private static CrafterControlMenu menu(CrafterCraftQueue.Position at, UUID viewer) {
        return new CrafterControlMenu(at, viewer, holder -> inventory(holder));
    }

    // InventoryType needs a running server, so the fakes never name one.
    private static Inventory inventory(Object holder) {
        return proxy(Inventory.class, (method, args) -> switch (method) {
            case "getHolder" -> holder;
            case "getSize" -> 27;
            case "getViewers" -> List.of();
            default -> null;
        });
    }

    private static InventoryView view(Inventory top, Inventory bottom) {
        Player player = proxy(Player.class, (method, args) -> switch (method) {
            case "getUniqueId" -> UUID.randomUUID();
            default -> null;
        });
        return proxy(InventoryView.class, (method, args) -> switch (method) {
            case "getTopInventory" -> top;
            case "getBottomInventory" -> bottom;
            case "getPlayer" -> player;
            case "getInventory" -> ((int) args[0]) < 27 ? top : bottom;
            case "convertSlot" -> args[0];
            case "countSlots" -> 27 + 36;
            default -> null;
        });
    }

    private static Block block(Material type, int x) {
        World world = proxy(World.class, (method, args) -> switch (method) {
            case "getUID" -> WORLD;
            default -> null;
        });
        return proxy(Block.class, (method, args) -> switch (method) {
            case "getType" -> type;
            case "getWorld" -> world;
            case "getX" -> x;
            case "getY" -> 64;
            case "getZ" -> AT.z();
            default -> null;
        });
    }

    private static PlayerInteractEvent interact(UUID id, boolean sneaking, Material type, EquipmentSlot hand) {
        Player player = proxy(Player.class, (method, args) -> switch (method) {
            case "getUniqueId" -> id;
            case "isSneaking" -> sneaking;
            default -> null;
        });
        return new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, null, block(type, AT.x()), BlockFace.UP, hand);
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
                        Object value = handler.handle(method.getName(), args);
                        if (value == null && method.getReturnType().isPrimitive()) {
                            Class<?> r = method.getReturnType();
                            yield r == boolean.class ? false : r == void.class ? null : r == long.class ? 0L
                                    : r == double.class ? 0d : r == float.class ? 0f : 0;
                        }
                        yield value;
                    }
                }));
    }

    @Test
    void theMenuKnowsItsCrafterOnly() {
        UUID viewer = UUID.randomUUID();
        CrafterControlMenu menu = menu(AT, viewer);
        assertSame(menu, CrafterControlListener.menuOf(menu.getInventory()));
        assertEquals(AT, menu.crafter());
        assertEquals(viewer, menu.viewer());
        assertNull(CrafterControlListener.menuOf(null));
        assertEquals(27, CrafterControl.SIZE);
        assertEquals("Crafter Control", CrafterControl.TITLE);
    }
}
