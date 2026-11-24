package com.ourserver.gamecore.compression;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The open Crafter Control menus, one per player. Main thread only. Used to refresh every viewer of
 * a Crafter after a change, and to close them when the Crafter is broken, its chunk unloads or the
 * plugin stops.
 */
final class CrafterMenus {

    private final Map<UUID, CrafterControlMenu> byViewer = new LinkedHashMap<>();

    /** Records a menu; a player's earlier one is replaced (it closed when this one opened). */
    void opened(CrafterControlMenu menu) {
        byViewer.put(menu.viewer(), Objects.requireNonNull(menu, "menu"));
    }

    /** Forgets a menu, only if it is still that player's current one. */
    void closed(CrafterControlMenu menu) {
        byViewer.remove(menu.viewer(), menu);
    }

    List<CrafterControlMenu> at(CrafterCraftQueue.Position crafter) {
        return byViewer.values().stream().filter(menu -> menu.crafter().equals(crafter)).toList();
    }

    List<CrafterControlMenu> inChunk(UUID world, int chunkX, int chunkZ) {
        return byViewer.values().stream().filter(menu -> menu.crafter().inChunk(world, chunkX, chunkZ)).toList();
    }

    List<CrafterControlMenu> all() {
        return new ArrayList<>(byViewer.values());
    }

    int size() {
        return byViewer.size();
    }
}
