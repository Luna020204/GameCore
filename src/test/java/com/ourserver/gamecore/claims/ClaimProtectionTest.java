package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.identity.permission.PermissionAction;
import com.ourserver.gamecore.identity.permission.PermissionContext;
import com.ourserver.gamecore.identity.permission.PermissionDecision;
import com.ourserver.gamecore.identity.permission.PermissionRegistry;
import com.ourserver.gamecore.identity.permission.PermissionTarget;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GC-103: roles, the protection policies through the real GC-003 registry, and the claim index. */
class ClaimProtectionTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID OWNER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID MANAGER = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID MEMBER = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID VISITOR = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final long NOW = 1_000_000;

    private static final ActiveClaim CLAIM = new ActiveClaim(
            new Claim(UUID.randomUUID(), OWNER, ClaimArea.between(WORLD, -20, -20, 20, 20), NOW - 1_000, NOW + 1_000),
            Map.of(MANAGER, ClaimRole.MANAGER, MEMBER, ClaimRole.MEMBER));

    private final PermissionRegistry permissions =
            PermissionRegistry.create(Logger.getLogger("test"), List.of(ClaimPolicies.provider()));

    @Test
    void ownerAndManagerMayDoEverythingMemberOnlyOpensAndUsesVisitorNothing() {
        for (ClaimAction action : ClaimAction.values()) {
            assertTrue(allowed(OWNER, CLAIM, action), "owner " + action);
            assertTrue(allowed(MANAGER, CLAIM, action), "manager " + action);
            assertFalse(allowed(VISITOR, CLAIM, action), "visitor " + action);
        }
        assertFalse(allowed(MEMBER, CLAIM, ClaimAction.BUILD));
        assertTrue(allowed(MEMBER, CLAIM, ClaimAction.OPEN_CONTAINER));
        assertTrue(allowed(MEMBER, CLAIM, ClaimAction.USE_BLOCK));
    }

    @Test
    void unclaimedAndExpiredLandIsOpenToEveryone() {
        ActiveClaim expired = new ActiveClaim(
                new Claim(UUID.randomUUID(), OWNER, CLAIM.claim().area(), NOW - 2_000, NOW), Map.of());

        for (ClaimAction action : ClaimAction.values()) {
            assertTrue(allowed(VISITOR, null, action), "unclaimed " + action);
            assertTrue(allowed(VISITOR, expired, action), "expired at this moment " + action);
        }
    }

    @Test
    void aDenialCarriesItsReasonAndAPlayerMessage() {
        PermissionDecision decision = permissions.check(ClaimAction.BUILD,
                new PermissionContext(VISITOR, new ClaimPolicies.Target(CLAIM, NOW)));

        PermissionDecision.Deny deny = assertInstanceOf(PermissionDecision.Deny.class, decision);
        assertEquals(ClaimPolicies.NOT_ALLOWED, deny.reason());
    }

    @Test
    void anotherTargetTypeIsRefusedWithoutRunningThePolicy() {
        PermissionTarget other = () -> "something else";

        assertFalse(ClaimPolicies.allowed(permissions.check(ClaimAction.BUILD, new PermissionContext(OWNER, other))));
    }

    @Test
    void actionIdsAreStable() {
        assertEquals(List.of("claim.build", "claim.open_container", "claim.use_block"),
                java.util.Arrays.stream(ClaimAction.values()).map(PermissionAction::id).toList());
    }

    @Test
    void rolesAndCodes() {
        assertEquals(ClaimRole.OWNER, CLAIM.roleOf(OWNER));
        assertEquals(ClaimRole.MANAGER, CLAIM.roleOf(MANAGER));
        assertEquals(ClaimRole.MEMBER, CLAIM.roleOf(MEMBER));
        assertEquals(ClaimRole.VISITOR, CLAIM.roleOf(VISITOR));
        assertEquals(ClaimRole.MANAGER, ClaimRole.grantable("Manager").orElseThrow());
        assertTrue(ClaimRole.grantable("owner").isEmpty());
        assertTrue(ClaimRole.grantable("visitor").isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> new ActiveClaim(CLAIM.claim(), Map.of(VISITOR, ClaimRole.OWNER)));
        assertEquals(ClaimRole.VISITOR, CLAIM.withoutMember(MEMBER).roleOf(MEMBER));
        assertEquals(ClaimRole.MANAGER, CLAIM.withMember(MEMBER, ClaimRole.MANAGER).roleOf(MEMBER));
    }

    // --- index ---

    @Test
    void theIndexFindsAClaimAcrossChunksIncludingNegativeOnes() {
        ClaimIndex index = new ClaimIndex();
        index.load(List.of(CLAIM));

        assertSame(CLAIM, index.at(WORLD, -20, -20, NOW).orElseThrow(), "chunk -2,-2");
        assertSame(CLAIM, index.at(WORLD, -1, 0, NOW).orElseThrow(), "chunk -1,0");
        assertSame(CLAIM, index.at(WORLD, 20, 20, NOW).orElseThrow(), "chunk 1,1");
        assertTrue(index.at(WORLD, 21, 0, NOW).isEmpty(), "just outside, same chunk");
        assertTrue(index.at(WORLD, -21, 0, NOW).isEmpty());
        assertTrue(index.at(UUID.randomUUID(), 0, 0, NOW).isEmpty(), "another world");
        assertTrue(index.at(WORLD, 0, 0, NOW + 1_000).isEmpty(), "expired");
    }

    @Test
    void puttingTheSameClaimAgainReplacesIt() {
        ClaimIndex index = new ClaimIndex();
        index.put(CLAIM);
        ActiveClaim changed = CLAIM.withoutMember(MEMBER);

        index.put(changed);

        assertSame(changed, index.at(WORLD, 0, 0, NOW).orElseThrow());
        assertEquals(1, index.size());
        assertSame(changed, index.byId(CLAIM.claim().claimId()).orElseThrow());
    }

    @Test
    void loadingReplacesEverything() {
        ClaimIndex index = new ClaimIndex();
        index.put(CLAIM);

        index.load(List.of());

        assertTrue(index.at(WORLD, 0, 0, NOW).isEmpty());
        assertEquals(0, index.size());
    }

    @Test
    void zonesAreEqualOnlyForTheSameClaimOrBothUnclaimed() {
        UUID a = UUID.randomUUID();

        assertTrue(ClaimProtectionListener.sameZone(null, null));
        assertTrue(ClaimProtectionListener.sameZone(a, a));
        assertFalse(ClaimProtectionListener.sameZone(a, null));
        assertFalse(ClaimProtectionListener.sameZone(a, UUID.randomUUID()));
    }

    private boolean allowed(UUID actor, ActiveClaim claim, ClaimAction action) {
        return ClaimPolicies.allowed(permissions.check(action,
                new PermissionContext(actor, new ClaimPolicies.Target(claim, NOW))));
    }
}
