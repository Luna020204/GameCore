package com.ourserver.gamecore.compression;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The Crafters with a compression craft waiting for the next tick, at most one each. A redstone
 * clock pulsing a Crafter again before its craft ran adds nothing; once it ran, the grid is empty
 * and the next pulse only waits. Kept in memory only: after a restart, a chunk unload or a plugin
 * disable the queue is gone and the grids still hold their items, so the next pulse crafts.
 * Main thread only.
 */
final class CrafterCraftQueue {

    /** A Crafter's block. */
    record Position(UUID world, int x, int y, int z) {

        Position {
            Objects.requireNonNull(world, "world");
        }

        boolean inChunk(UUID world, int chunkX, int chunkZ) {
            return this.world.equals(world) && (x >> 4) == chunkX && (z >> 4) == chunkZ;
        }
    }

    private final Set<Position> queued = new HashSet<>();
    // Crafters cancelled at HIGH for a full grid, until MONITOR of the same event.
    private final Set<Position> ready = new HashSet<>();

    /**
     * The HIGH handler: whether to cancel the craft. Only a Crafter without the mode crafts the
     * vanilla way; a ready one is remembered for MONITOR.
     */
    boolean onHigh(Position position, CrafterCompression.Decision decision) {
        Objects.requireNonNull(position, "position");
        switch (decision) {
            case VANILLA -> {
                return false;
            }
            case COMPRESS -> ready.add(position);
            case WAIT -> ready.remove(position);
        }
        return true;
    }

    /**
     * The MONITOR handler, which only reads the event: whether to schedule a craft for the next tick.
     * Only when HIGH found the Crafter ready, the craft is still cancelled (no plugin uncancelled it
     * for a vanilla craft), and no craft already waits.
     */
    boolean onMonitor(Position position, boolean cancelled) {
        return ready.remove(position) && cancelled && offer(position);
    }

    /** Adds the Crafter; false when it already waits, so no second task is scheduled. */
    boolean offer(Position position) {
        return queued.add(Objects.requireNonNull(position, "position"));
    }

    /** Removes the Crafter as its task starts; false when it was dropped meanwhile. */
    boolean take(Position position) {
        return queued.remove(position);
    }

    /** Drops every Crafter of an unloading chunk; their tasks then do nothing. */
    void dropChunk(UUID world, int chunkX, int chunkZ) {
        queued.removeIf(position -> position.inChunk(world, chunkX, chunkZ));
    }

    void clear() {
        queued.clear();
        ready.clear();
    }

    int size() {
        return queued.size();
    }
}
