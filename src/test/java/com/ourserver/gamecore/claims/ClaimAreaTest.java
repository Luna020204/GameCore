package com.ourserver.gamecore.claims;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GC-101: claim rectangles (GDD 2.3, test list 9.1). */
class ClaimAreaTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID NETHER = UUID.fromString("00000000-0000-4000-8000-000000000002");

    @Test
    void aSingleBlockIsArea1() {
        assertEquals(1, ClaimArea.between(WORLD, 5, 5, 5, 5).area());
    }

    @Test
    void cornersInAnyOrderAndNegativeCoordinatesMakeTheSameRectangle() {
        ClaimArea a = ClaimArea.between(WORLD, -10, 20, 21, -11);
        ClaimArea b = ClaimArea.between(WORLD, 21, -11, -10, 20);

        assertEquals(a, b);
        assertEquals(new ClaimArea(WORLD, -10, -11, 21, 20), a);
        assertEquals(32L * 32L, a.area(), "(|21 - -10| + 1) x (|20 - -11| + 1)");
    }

    @Test
    void theStarterAndTotalLimitsAreExactRectangles() {
        assertEquals(1_024, ClaimArea.between(WORLD, 0, 0, 31, 31).area());
        assertEquals(32_768, ClaimArea.between(WORLD, 0, 0, 255, 127).area());
    }

    @Test
    void bothCornersAndTheEdgesAreInside() {
        ClaimArea area = ClaimArea.between(WORLD, 0, 0, 9, 4);

        assertTrue(area.contains(WORLD, 0, 0));
        assertTrue(area.contains(WORLD, 9, 4));
        assertTrue(area.contains(WORLD, 9, 0));
        assertFalse(area.contains(WORLD, 10, 0));
        assertFalse(area.contains(WORLD, 0, -1));
        assertFalse(area.contains(NETHER, 1, 1), "another world");
    }

    @Test
    void touchingCornersOverlapButNeighboursDoNot() {
        ClaimArea area = ClaimArea.between(WORLD, 0, 0, 9, 9);

        assertTrue(area.overlaps(ClaimArea.between(WORLD, 9, 9, 20, 20)), "shares the corner column");
        assertTrue(area.overlaps(ClaimArea.between(WORLD, 3, 3, 4, 4)), "inside");
        assertTrue(area.overlaps(ClaimArea.between(WORLD, -5, -5, 50, 50)), "around");
        assertFalse(area.overlaps(ClaimArea.between(WORLD, 10, 0, 20, 9)), "next to it");
        assertFalse(area.overlaps(ClaimArea.between(NETHER, 0, 0, 9, 9)), "same numbers, another world");
    }

    @Test
    void cornersBeyondTheWorldBorderAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> ClaimArea.between(WORLD, 0, 0, 30_000_001, 0));
        assertThrows(IllegalArgumentException.class, () -> new ClaimArea(WORLD, 5, 0, 4, 0));
        assertEquals(60_000_001L * 60_000_001L,
                ClaimArea.between(WORLD, -30_000_000, -30_000_000, 30_000_000, 30_000_000).area(), "no overflow");
    }

    @Test
    void aClaimIsActiveFromCreationUntilJustBeforeExpiry() {
        Claim claim = new Claim(UUID.randomUUID(), UUID.randomUUID(), ClaimArea.between(WORLD, 0, 0, 1, 1), 1_000, 2_000);

        assertFalse(claim.isActiveAt(999));
        assertTrue(claim.isActiveAt(1_000));
        assertTrue(claim.isActiveAt(1_999));
        assertFalse(claim.isActiveAt(2_000), "protection ends at the moment of expiry");
        assertThrows(IllegalArgumentException.class,
                () -> new Claim(UUID.randomUUID(), UUID.randomUUID(), claim.area(), 5, 5));
    }

    @Test
    void rejectionsHaveMessages() {
        for (ClaimService.Rejection reason : ClaimService.Rejection.values()) {
            assertFalse(ClaimCommand.explain(reason).isBlank(), reason.name());
        }
    }
}
