package com.ourserver.gamecore.claims;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Claims in memory, for checks that must not wait for the database: every block event (GC-103).
 * Loaded once at startup and updated whenever a claim or its members change. Thread-safe: reads
 * never block, and each claim is an immutable {@link ActiveClaim}.
 *
 * <p>Claims are found through the chunks they touch, so a lookup only looks at the claims of one
 * chunk. Expired claims stay in the index until the next restart, but a lookup never returns one.
 */
public final class ClaimIndex {

    private final Map<ChunkKey, List<ActiveClaim>> byChunk = new ConcurrentHashMap<>();
    private final Map<UUID, ActiveClaim> byId = new ConcurrentHashMap<>();

    /** Replaces everything with these claims. */
    synchronized void load(Collection<ActiveClaim> claims) {
        byChunk.clear();
        byId.clear();
        claims.forEach(this::put);
    }

    /** Adds a claim, or replaces the claim with the same ID (for a member change). */
    synchronized void put(ActiveClaim active) {
        Objects.requireNonNull(active, "active");
        ActiveClaim old = byId.put(active.claim().claimId(), active);
        if (old != null) {
            forEachChunk(old.claim().area(), key -> byChunk.computeIfPresent(key, (k, list) -> {
                list.removeIf(entry -> entry.claim().claimId().equals(old.claim().claimId()));
                return list.isEmpty() ? null : list;
            }));
        }
        forEachChunk(active.claim().area(), key -> byChunk.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>()).add(active));
    }

    /** The claim active at {@code now} over this block column, if any. */
    public Optional<ActiveClaim> at(UUID world, int x, int z, long now) {
        List<ActiveClaim> candidates = byChunk.get(new ChunkKey(world, x >> 4, z >> 4));
        if (candidates == null) {
            return Optional.empty();
        }
        for (ActiveClaim candidate : candidates) {
            Claim claim = candidate.claim();
            if (claim.isActiveAt(now) && claim.area().contains(world, x, z)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    /** Whether a claim active at {@code now} shares at least one block column with {@code area}. */
    public boolean overlapsActive(ClaimArea area, long now) {
        boolean[] found = {false};
        forEachChunk(area, key -> {
            List<ActiveClaim> candidates = byChunk.get(key);
            if (!found[0] && candidates != null) {
                for (ActiveClaim candidate : candidates) {
                    if (candidate.claim().isActiveAt(now) && candidate.claim().area().overlaps(area)) {
                        found[0] = true;
                        return;
                    }
                }
            }
        });
        return found[0];
    }

    /**
     * The claims active at {@code now} that reach into the square of {@code radius} blocks around this
     * block column, each once, nearest first.
     */
    public List<ActiveClaim> near(UUID world, int x, int z, int radius, long now) {
        if (radius < 0) {
            throw new IllegalArgumentException("radius must not be negative: " + radius);
        }
        Map<UUID, ActiveClaim> found = new java.util.LinkedHashMap<>();
        for (int cx = (x - radius) >> 4; cx <= (x + radius) >> 4; cx++) {
            for (int cz = (z - radius) >> 4; cz <= (z + radius) >> 4; cz++) {
                List<ActiveClaim> candidates = byChunk.get(new ChunkKey(world, cx, cz));
                if (candidates == null) {
                    continue;
                }
                for (ActiveClaim candidate : candidates) {
                    ClaimArea area = candidate.claim().area();
                    if (candidate.claim().isActiveAt(now) && area.world().equals(world)
                            && distance(area, x, z) <= radius) {
                        found.putIfAbsent(candidate.claim().claimId(), candidate);
                    }
                }
            }
        }
        return found.values().stream()
                .sorted(java.util.Comparator.comparingLong(active -> distance(active.claim().area(), x, z)))
                .toList();
    }

    // Blocks from the column to the nearest column of the area along the farther axis; 0 inside it.
    private static long distance(ClaimArea area, int x, int z) {
        long dx = Math.max(0, Math.max((long) area.minX() - x, (long) x - area.maxX()));
        long dz = Math.max(0, Math.max((long) area.minZ() - z, (long) z - area.maxZ()));
        return Math.max(dx, dz);
    }

    /** A claim by ID, active or not, if it was loaded or created since startup. */
    public Optional<ActiveClaim> byId(UUID claimId) {
        return Optional.ofNullable(byId.get(claimId));
    }

    /** The indexed claims of one owner, active or not. */
    public List<ActiveClaim> ofOwner(UUID owner) {
        return byId.values().stream().filter(active -> active.claim().owner().equals(owner)).toList();
    }

    /** How many claims are indexed, expired ones included. */
    public int size() {
        return byId.size();
    }

    private static void forEachChunk(ClaimArea area, java.util.function.Consumer<ChunkKey> action) {
        for (int cx = area.minX() >> 4; cx <= area.maxX() >> 4; cx++) {
            for (int cz = area.minZ() >> 4; cz <= area.maxZ() >> 4; cz++) {
                action.accept(new ChunkKey(area.world(), cx, cz));
            }
        }
    }

    private record ChunkKey(UUID world, int x, int z) {
    }
}
