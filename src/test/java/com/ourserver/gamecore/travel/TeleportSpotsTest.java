package com.ourserver.gamecore.travel;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The columns a claim teleport tries and what counts as a safe spot. */
class TeleportSpotsTest {

    @Test
    void theCentreComesFirstAndEveryColumnIsInsideAndDifferent() {
        List<int[]> spots = TeleportSpots.candidates(-16, -16, 15, 15);
        assertArrayEquals(new int[]{-1, -1}, spots.getFirst());
        assertEquals(17, spots.size(), "the centre and 8 directions at 4 and at 8 blocks");
        Set<String> seen = new HashSet<>();
        for (int[] spot : spots) {
            assertTrue(spot[0] >= -16 && spot[0] <= 15 && spot[1] >= -16 && spot[1] <= 15);
            assertTrue(seen.add(spot[0] + "," + spot[1]));
        }
    }

    @Test
    void aSmallAreaKeepsItsColumnsInsideWithoutRepeats() {
        List<int[]> spots = TeleportSpots.candidates(100, 200, 103, 203);
        assertArrayEquals(new int[]{101, 201}, spots.getFirst());
        for (int[] spot : spots) {
            assertTrue(spot[0] >= 100 && spot[0] <= 103 && spot[1] >= 200 && spot[1] <= 203);
        }
        assertEquals(9, spots.size(), "only the corners and edges of a 4 x 4 area are left");
    }

    @Test
    void solidGroundWithRoomAboveIsSafe() {
        assertTrue(TeleportSpots.safe("GRASS_BLOCK", true, "AIR", true, "AIR", true));
        assertTrue(TeleportSpots.safe("STONE", true, "SHORT_GRASS", true, "AIR", true));
        assertFalse(TeleportSpots.safe("MAGMA_BLOCK", true, "AIR", true, "AIR", true));
        assertFalse(TeleportSpots.safe("OAK_LEAVES", true, "AIR", true, "AIR", true));
        assertFalse(TeleportSpots.safe("WATER", false, "AIR", true, "AIR", true));
        assertFalse(TeleportSpots.safe("STONE", true, "FIRE", true, "AIR", true));
        assertFalse(TeleportSpots.safe("STONE", true, "AIR", true, "STONE", false));
        assertFalse(TeleportSpots.safe("STONE", true, "COBWEB", true, "AIR", true));
    }

    @Test
    void openWaterIsTheFallbackOverTheSea() {
        assertTrue(TeleportSpots.safeOnWater("WATER", "AIR", true, "AIR", true));
        assertFalse(TeleportSpots.safeOnWater("LAVA", "AIR", true, "AIR", true));
        assertFalse(TeleportSpots.safeOnWater("WATER", "WATER", false, "AIR", true));
        assertFalse(TeleportSpots.safeOnWater("STONE", "AIR", true, "AIR", true));
    }
}
