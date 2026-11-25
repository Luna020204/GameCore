package com.ourserver.gamecore.world;

import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityChangeBlockEvent;

/**
 * Farmland is never trampled back to dirt, anywhere on the server, by players or mobs.
 *
 * <p>In Paper 26.3, {@code FarmBlock#fallOn} (a living entity landing on farmland) fires
 * {@code PlayerInteractEvent} (PHYSICAL, players) or {@code EntityInteractEvent} (other entities),
 * then {@link EntityChangeBlockEvent} from farmland to dirt, then changes the block. Only that last
 * change is cancelled, so the interact events and anything else listening to them are untouched.
 *
 * <p>Farmland drying out without water ({@code randomTick}) and farmland under a newly placed block
 * ({@code tick}) go through {@code turnToBaseBlock} without an entity, which fires
 * {@code BlockFadeEvent} instead: both stay vanilla. Breaking, tilling, planting and harvesting are
 * not this event and are not affected; claims still decide who may do those.
 *
 * <p>LOWEST, so a trample is settled before claim protection looks at the event and no denial
 * message is sent to a member walking through a claim's farm.
 */
public final class FarmlandTrampleListener implements Listener {

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onTrample(EntityChangeBlockEvent event) {
        if (tramples(event.getBlock().getType(), event.getTo())) {
            event.setCancelled(true);
        }
    }

    /** Farmland turning into anything else under an entity. */
    static boolean tramples(Material from, Material to) {
        return from == Material.FARMLAND && to != Material.FARMLAND;
    }
}
