package com.ourserver.gamecore.claims;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where the particle outline of a claim or selection is drawn. */
class ClaimOutlineTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000001");

    private static Set<String> keys(List<double[]> points) {
        Set<String> keys = new HashSet<>();
        points.forEach(point -> keys.add(point[0] + "," + point[1]));
        return keys;
    }

    @Test
    void aSmallClaimIsOutlinedOnItsOuterBlockEdgesOncePerBlock() {
        // Blocks 0..9 on both axes: the edge runs from 0.0 to 10.0.
        List<double[]> points = ClaimOutline.points(ClaimArea.between(WORLD, 0, 0, 9, 9), 5, 5);
        Set<String> keys = keys(points);

        assertEquals(40, points.size());
        assertEquals(points.size(), keys.size());
        assertTrue(keys.containsAll(Set.of("0.0,0.0", "10.0,0.0", "0.0,10.0", "10.0,10.0")));
        for (double[] point : points) {
            boolean onEdge = point[0] == 0 || point[0] == 10 || point[1] == 0 || point[1] == 10;
            assertTrue(onEdge, point[0] + "," + point[1]);
        }
    }

    @Test
    void aOneBlockClaimHasItsFourCorners() {
        assertEquals(Set.of("3.0,-2.0", "4.0,-2.0", "3.0,-1.0", "4.0,-1.0"),
                keys(ClaimOutline.points(ClaimArea.between(WORLD, 3, -2, 3, -2), 3, -2)));
    }

    @Test
    void aBigClaimIsThinnedAndKeepsItsCorners() {
        // 2,000 x 2,000 blocks; the viewer stands near a corner, so only nearby edges are drawn.
        ClaimArea big = ClaimArea.between(WORLD, 0, 0, 1_999, 1_999);
        List<double[]> points = ClaimOutline.points(big, 0, 0);

        assertTrue(points.size() <= ClaimOutline.MAX_POINTS, "points: " + points.size());
        assertTrue(keys(points).contains("0.0,0.0"));
        for (double[] point : points) {
            assertTrue(Math.abs(point[0]) <= ClaimOutline.VIEW_RADIUS && Math.abs(point[1]) <= ClaimOutline.VIEW_RADIUS);
        }
    }

    @Test
    void nothingIsDrawnWhenTheViewerIsFarFromEveryEdge() {
        ClaimArea big = ClaimArea.between(WORLD, 0, 0, 999, 999);

        assertEquals(List.of(), ClaimOutline.points(big, 500, 500));
    }
}
