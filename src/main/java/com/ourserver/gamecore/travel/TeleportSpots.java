package com.ourserver.gamecore.travel;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Where a teleport into an area may land, without a server: the columns to try and what is safe. */
final class TeleportSpots {

    /** How far from the centre, in blocks, other columns are tried when the centre is not safe. */
    static final int[] OFFSETS = {0, 4, 8};

    /** Solid blocks that hurt to stand on. */
    static final Set<String> HARMFUL_GROUND = Set.of("MAGMA_BLOCK", "CACTUS", "CAMPFIRE", "SOUL_CAMPFIRE",
            "POINTED_DRIPSTONE");

    /** Passable blocks that hurt or trap a player standing in them. */
    static final Set<String> HARMFUL_SPACE = Set.of("FIRE", "SOUL_FIRE", "SWEET_BERRY_BUSH", "WITHER_ROSE",
            "POWDER_SNOW", "COBWEB", "END_PORTAL", "NETHER_PORTAL");

    private TeleportSpots() {
    }

    /**
     * The block columns to try, centre first, then 4 and 8 blocks out in each direction and on
     * the diagonals, kept inside the area. Each entry is {x, z}; no column appears twice.
     */
    static List<int[]> candidates(int minX, int minZ, int maxX, int maxZ) {
        int cx = Math.floorDiv(minX + maxX, 2);
        int cz = Math.floorDiv(minZ + maxZ, 2);
        Set<Long> seen = new LinkedHashSet<>();
        List<int[]> spots = new ArrayList<>();
        for (int d : OFFSETS) {
            for (int[] dir : new int[][]{{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}}) {
                int x = Math.max(minX, Math.min(maxX, cx + dir[0] * d));
                int z = Math.max(minZ, Math.min(maxZ, cz + dir[1] * d));
                if (seen.add(((long) x << 32) ^ (z & 0xffffffffL))) {
                    spots.add(new int[]{x, z});
                }
            }
        }
        return spots;
    }

    /** A claim over the sea has no dry ground: then a player may land on still water with air above. */
    static boolean safeOnWater(String ground, String feet, boolean feetPassable, String head, boolean headPassable) {
        return "WATER".equals(ground) && feetPassable && !"WATER".equals(feet) && !HARMFUL_SPACE.contains(feet)
                && headPassable && !HARMFUL_SPACE.contains(head);
    }

    /** Whether a player can stand on {@code ground} with their feet and head in the two blocks above. */
    static boolean safe(String ground, boolean groundSolid, String feet, boolean feetPassable, String head,
                        boolean headPassable) {
        return groundSolid && !HARMFUL_GROUND.contains(ground) && !ground.endsWith("LEAVES")
                && feetPassable && !HARMFUL_SPACE.contains(feet)
                && headPassable && !HARMFUL_SPACE.contains(head);
    }
}
