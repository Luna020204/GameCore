package com.ourserver.gamecore.compression;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.Crafter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrafterPendingGuardTest {

    private static final NamespacedKey MODE = new NamespacedKey("gamecore", "crafter_compression");
    private static final NamespacedKey PENDING = new NamespacedKey("gamecore", "crafter_compression_pending");
    private static final String RECORD = CrafterCompression.pendingRecord(UUID.randomUUID(), 1L, "chest north 0 0 0", 0);

    private final CrafterBlocks blocks = new CrafterBlocks(MODE, PENDING);
    private final CrafterPendingGuard guard = new CrafterPendingGuard(blocks);
    private final List<Component> messages = new ArrayList<>();

    @Test
    void aCrafterWithAnUnconfirmedCraftCannotBeBrokenByAnyone() {
        Map<NamespacedKey, Object> data = pendingData();
        BlockBreakEvent event = new BlockBreakEvent(crafter(data), player());

        guard.onBreak(event);

        assertTrue(event.isCancelled(), "admins too: the marker is the only record to refund from");
        assertEquals(List.of(CrafterPendingGuard.PROTECTED), messages);
        assertEquals(RECORD, data.get(PENDING), "the marker is kept");

        event.setCancelled(false); // another plugin uncancels it
        guard.onBreakLast(event);
        assertTrue(event.isCancelled(), "cancelled again last");
    }

    @Test
    void afterAnAdminResolvesItTheCrafterBreaksNormally() {
        Map<NamespacedKey, Object> data = pendingData();
        Block crafter = crafter(data);
        assertTrue(guard.isProtected(crafter));

        assertTrue(blocks.clearPending(pdc(data), RECORD)); // what resolve delivered|refund does to the marker

        BlockBreakEvent event = new BlockBreakEvent(crafter, player());
        guard.onBreak(event);
        guard.onBreakLast(event);
        assertFalse(event.isCancelled());
        assertTrue(messages.isEmpty());
    }

    @Test
    void normalCraftersAndOtherBlocksBreakAsUsual() {
        Map<NamespacedKey, Object> compressing = new HashMap<>();
        compressing.put(MODE, UUID.randomUUID().toString());
        for (Block block : List.of(crafter(new HashMap<>()), crafter(compressing), block(Material.STONE, null))) {
            BlockBreakEvent event = new BlockBreakEvent(block, player());
            guard.onBreak(event);
            guard.onBreakLast(event);
            assertFalse(event.isCancelled(), block.getType() + " with " + block.getState(false));
        }
        assertTrue(messages.isEmpty());
    }

    @Test
    void explosionsSpareOnlyTheProtectedCrafter() {
        Block pending = crafter(pendingData());
        Block normal = crafter(new HashMap<>());
        Block stone = block(Material.STONE, null);
        List<Block> exploded = new ArrayList<>(List.of(stone, pending, normal));

        guard.keepProtected(exploded);

        assertEquals(List.of(stone, normal), exploded, "the rest of the explosion is unchanged");
        guard.keepProtected(exploded);
        assertEquals(List.of(stone, normal), exploded);
    }

    @Test
    void everyRemovalEventIsGuardedFirstAndLast() throws Exception {
        assertGuard("onBreak", BlockBreakEvent.class, EventPriority.LOW);
        assertGuard("onBreakLast", BlockBreakEvent.class, EventPriority.HIGHEST);
        assertGuard("onEntityExplode", EntityExplodeEvent.class, EventPriority.LOW);
        assertGuard("onEntityExplodeLast", EntityExplodeEvent.class, EventPriority.HIGHEST);
        assertGuard("onBlockExplode", BlockExplodeEvent.class, EventPriority.LOW);
        assertGuard("onBlockExplodeLast", BlockExplodeEvent.class, EventPriority.HIGHEST);
        assertGuard("onEntityChangeBlock", EntityChangeBlockEvent.class, EventPriority.LOW);
        // The menus only close on a break that really happens.
        EventHandler menuClose = CrafterControlListener.class.getDeclaredMethod("onBreak", BlockBreakEvent.class)
                .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.MONITOR, menuClose.priority());
        assertTrue(menuClose.ignoreCancelled());
    }

    private static void assertGuard(String name, Class<?> event, EventPriority priority) throws NoSuchMethodException {
        EventHandler handler = CrafterPendingGuard.class.getDeclaredMethod(name, event).getAnnotation(EventHandler.class);
        assertEquals(priority, handler.priority(), name);
    }

    // --- fakes

    private static Map<NamespacedKey, Object> pendingData() {
        Map<NamespacedKey, Object> data = new HashMap<>();
        data.put(MODE, UUID.randomUUID().toString());
        data.put(PENDING, RECORD);
        return data;
    }

    private Player player() {
        return proxy(Player.class, (method, args) -> {
            if (method.equals("sendMessage") && args.length == 1 && args[0] instanceof Component message) {
                messages.add(message);
            }
            return null;
        });
    }

    private static Block crafter(Map<NamespacedKey, Object> data) {
        Crafter state = proxy(Crafter.class, (method, args) -> method.equals("getPersistentDataContainer") ? pdc(data) : null);
        return block(Material.CRAFTER, state);
    }

    private static Block block(Material type, Object state) {
        return proxy(Block.class, (method, args) -> switch (method) {
            case "getType" -> type;
            case "getState" -> state;
            default -> null;
        });
    }

    private static PersistentDataContainer pdc(Map<NamespacedKey, Object> values) {
        return proxy(PersistentDataContainer.class, (method, args) -> switch (method) {
            case "has" -> values.containsKey((NamespacedKey) args[0]);
            case "get" -> values.get((NamespacedKey) args[0]);
            case "remove" -> values.remove((NamespacedKey) args[0]) == null ? null : null;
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
                        if (value == null && method.getReturnType() == boolean.class) {
                            yield false;
                        }
                        yield value;
                    }
                }));
    }
}
