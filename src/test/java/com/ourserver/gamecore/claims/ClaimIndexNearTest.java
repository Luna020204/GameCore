package com.ourserver.gamecore.claims;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** MS-107: finding the claims near a player, for always-on claim borders. */
class ClaimIndexNearTest {

    private static final long NOW = 1_000_000L;
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID NETHER = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID OWNER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID FRIEND = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID STRANGER = UUID.fromString("33333333-3333-4333-8333-333333333333");

    @Test
    void returnsActiveClaimsWithinTheRadiusNearestFirstAndEachOnce() {
        ActiveClaim far = claim(WORLD, 40, 0, 60, 20, NOW + 1);        // 40 blocks east
        ActiveClaim inside = claim(WORLD, -10, -10, 10, 10, NOW + 1);  // the player stands in it
        ActiveClaim big = claim(WORLD, -100, 30, 100, 90, NOW + 1);    // touches many chunks, 30 blocks south
        ActiveClaim tooFar = claim(WORLD, 200, 200, 210, 210, NOW + 1);
        ClaimIndex index = index(far, inside, big, tooFar);

        assertEquals(List.of(inside, big, far), index.near(WORLD, 0, 0, 48, NOW));
        assertEquals(List.of(inside), index.near(WORLD, 0, 0, 29, NOW));
        assertEquals(List.of(inside, big), index.near(WORLD, 0, 0, 30, NOW));
    }

    @Test
    void leavesOutExpiredClaimsAndOtherWorlds() {
        ActiveClaim expired = claim(WORLD, 0, 0, 5, 5, NOW);
        ActiveClaim nether = claim(NETHER, 0, 0, 5, 5, NOW + 1);
        ClaimIndex index = index(expired, nether);

        assertEquals(List.of(), index.near(WORLD, 0, 0, 48, NOW));
        assertEquals(List.of(nether), index.near(NETHER, 0, 0, 48, NOW));
    }

    @Test
    void worksAcrossNegativeChunkBoundaries() {
        ActiveClaim west = claim(WORLD, -40, -40, -33, -33, NOW + 1);
        ClaimIndex index = index(west);

        assertEquals(List.of(west), index.near(WORLD, -17, -17, 16, NOW));
        assertEquals(List.of(), index.near(WORLD, -17, -17, 15, NOW));
    }

    @Test
    void aNegativeRadiusIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new ClaimIndex().near(WORLD, 0, 0, -1, NOW));
    }

    @Test
    void ownersAndMembersSeeGreenAndEveryoneElseRed() {
        ActiveClaim claim = claim(WORLD, 0, 0, 5, 5, NOW + 1).withMember(FRIEND, ClaimRole.MEMBER);

        assertEquals(ClaimOutline.Kind.OWN_CLAIM, ClaimBorders.kind(claim, OWNER));
        assertEquals(ClaimOutline.Kind.OWN_CLAIM, ClaimBorders.kind(claim, FRIEND));
        assertEquals(ClaimOutline.Kind.OTHER_CLAIM, ClaimBorders.kind(claim, STRANGER));
    }

    private static ActiveClaim claim(UUID world, int x1, int z1, int x2, int z2, long expiresAt) {
        return new ActiveClaim(new Claim(UUID.randomUUID(), OWNER, ClaimArea.between(world, x1, z1, x2, z2), 0, expiresAt),
                Map.of());
    }

    private static ClaimIndex index(ActiveClaim... claims) {
        ClaimIndex index = new ClaimIndex();
        index.load(List.of(claims));
        return index;
    }
}
