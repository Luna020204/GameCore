package com.ourserver.gamecore.claims;

import java.util.Objects;
import java.util.UUID;

/**
 * A claim's footprint (GC-101, GDD 2.3): a rectangle on the XZ plane of one world, covering the full
 * height. Both corners are inside it. Plain data, so it can be tested without a server.
 *
 * <p>Area = (|x2 - x1| + 1) × (|z2 - z1| + 1); a single block is 1.
 *
 * @param world the world's UUID
 */
public record ClaimArea(UUID world, int minX, int minZ, int maxX, int maxZ) {

    /** The world border's limit: no claim reaches past it. */
    public static final int MAX_COORDINATE = 30_000_000;

    public ClaimArea {
        Objects.requireNonNull(world, "world");
        if (minX > maxX || minZ > maxZ) {
            throw new IllegalArgumentException("min must not be above max: " + minX + ".." + maxX + ", " + minZ + ".." + maxZ);
        }
        if (minX < -MAX_COORDINATE || maxX > MAX_COORDINATE || minZ < -MAX_COORDINATE || maxZ > MAX_COORDINATE) {
            throw new IllegalArgumentException("Claim corners must be within ±" + MAX_COORDINATE);
        }
    }

    /** The rectangle with these two corners, in any order. */
    public static ClaimArea between(UUID world, int x1, int z1, int x2, int z2) {
        return new ClaimArea(world, Math.min(x1, x2), Math.min(z1, z2), Math.max(x1, x2), Math.max(z1, z2));
    }

    /** Blocks covered on the XZ plane. */
    public long area() {
        return ((long) maxX - minX + 1) * ((long) maxZ - minZ + 1);
    }

    public long width() {
        return (long) maxX - minX + 1;
    }

    public long length() {
        return (long) maxZ - minZ + 1;
    }

    /** Whether a block column of this world is inside. */
    public boolean contains(UUID world, int x, int z) {
        return this.world.equals(world) && x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    /** Whether the two share at least one block column. Rectangles in different worlds never overlap. */
    public boolean overlaps(ClaimArea other) {
        Objects.requireNonNull(other, "other");
        return world.equals(other.world)
                && minX <= other.maxX && other.minX <= maxX
                && minZ <= other.maxZ && other.minZ <= maxZ;
    }
}
