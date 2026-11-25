package com.ourserver.gamecore.world;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Farmland never turns to dirt under a player or a mob (Paper 26.3 FarmBlock#fallOn fires
 * EntityChangeBlockEvent FARMLAND to DIRT before the change). Drying out and blocks placed on top
 * fire BlockFadeEvent, which this listener does not handle, so they stay vanilla.
 */
class FarmlandTrampleListenerTest {

    private final FarmlandTrampleListener listener = new FarmlandTrampleListener();

    @Test
    void playersAndMobsNeverTrampleFarmland() {
        for (Entity walker : List.of(entity(Player.class), entity(Zombie.class), entity(Cow.class), entity(Sheep.class),
                entity(Villager.class))) {
            EntityChangeBlockEvent event = new EntityChangeBlockEvent(walker, block(Material.FARMLAND), data(Material.DIRT));
            listener.onTrample(event);
            assertTrue(event.isCancelled(), walker + " trampled farmland");
        }
    }

    @Test
    void otherBlockChangesAreLeftAlone() {
        EntityChangeBlockEvent till = new EntityChangeBlockEvent(entity(Player.class), block(Material.DIRT), data(Material.FARMLAND));
        EntityChangeBlockEvent strip = new EntityChangeBlockEvent(entity(Player.class), block(Material.OAK_LOG), data(Material.STRIPPED_OAK_LOG));
        EntityChangeBlockEvent harvest = new EntityChangeBlockEvent(entity(Villager.class), block(Material.WHEAT), data(Material.AIR));
        EntityChangeBlockEvent sameFarmland = new EntityChangeBlockEvent(entity(Player.class), block(Material.FARMLAND), data(Material.FARMLAND));

        for (EntityChangeBlockEvent event : List.of(till, strip, harvest, sameFarmland)) {
            listener.onTrample(event);
            assertFalse(event.isCancelled(), event.getBlock().getType() + " to " + event.getTo());
        }
    }

    @Test
    void itRunsFirstAndOnlyOnTheTrampleEvent() throws Exception {
        Method[] handlers = FarmlandTrampleListener.class.getDeclaredMethods();
        long count = java.util.Arrays.stream(handlers).filter(method -> method.isAnnotationPresent(EventHandler.class)).count();
        assertEquals(1, count, "no BlockFadeEvent, PlayerInteractEvent or EntityInteractEvent handler: drying, "
                + "blocks placed on top and pressure plates stay vanilla");
        Method trample = FarmlandTrampleListener.class.getDeclaredMethod("onTrample", EntityChangeBlockEvent.class);
        assertEquals(EventPriority.LOWEST, trample.getAnnotation(EventHandler.class).priority());
        assertTrue(FarmlandTrampleListener.tramples(Material.FARMLAND, Material.DIRT));
        assertFalse(FarmlandTrampleListener.tramples(Material.DIRT, Material.FARMLAND));
    }

    // --- fakes

    private static final World WORLD = proxy(World.class, name -> name.equals("getUID") ? UUID.randomUUID() : null);

    private static Block block(Material type) {
        return proxy(Block.class, name -> switch (name) {
            case "getType" -> type;
            case "getWorld" -> WORLD;
            default -> null;
        });
    }

    private static BlockData data(Material to) {
        return proxy(BlockData.class, name -> name.equals("getMaterial") ? to : null);
    }

    private static <T extends Entity> T entity(Class<T> type) {
        return proxy(type, name -> name.equals("getUniqueId") ? UUID.randomUUID() : null);
    }

    private interface Handler {
        Object handle(String method);
    }

    private static <T> T proxy(Class<T> type, Handler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> type.getSimpleName();
                    default -> {
                        Object value = handler.handle(method.getName());
                        if (value == null && method.getReturnType() == boolean.class) {
                            yield false;
                        }
                        yield value;
                    }
                }));
    }
}
