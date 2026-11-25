package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.claims.ActiveClaim;
import com.ourserver.gamecore.claims.Claim;
import com.ourserver.gamecore.claims.ClaimAction;
import com.ourserver.gamecore.claims.ClaimArea;
import com.ourserver.gamecore.claims.ClaimPolicies;
import com.ourserver.gamecore.claims.ClaimRole;
import com.ourserver.gamecore.identity.permission.PermissionContext;
import com.ourserver.gamecore.identity.permission.PermissionDecision;
import com.ourserver.gamecore.identity.permission.PermissionRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * PR 0 of Claim Settings: who may do what with a Crafter in a claim on main b437c84, pinned before
 * Claim Settings. Crafter Compression stays role-based in that design, so these must not change.
 *
 * <ul>
 *   <li>Right-clicking a Crafter is opening a container (claim protection, {@code claim.open_container}):
 *       Owner, Manager and Member reach the Crafter Control menu, a Visitor gets vanilla's refusal.</li>
 *   <li>The menu's "open the Crafter" button makes the same {@code claim.open_container} check.</li>
 *   <li>Switching compression mode (menu toggle and {@code /crafter}) is for the Owner, a Manager or
 *       a {@code gamecore.admin}; never a Member or Visitor, and only an admin outside claims.</li>
 * </ul>
 */
class CrafterAccessBaselineTest {

    private static final UUID OWNER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID MANAGER = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID MEMBER = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID VISITOR = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final long NOW = 1_000_000;

    private static final ActiveClaim CLAIM = new ActiveClaim(
            new Claim(UUID.randomUUID(), OWNER, new ClaimArea(UUID.randomUUID(), 0, 0, 15, 15), NOW - 1_000, NOW + 1_000),
            Map.of(MANAGER, ClaimRole.MANAGER, MEMBER, ClaimRole.MEMBER));

    private final PermissionRegistry permissions =
            PermissionRegistry.create(Logger.getLogger("test"), List.of(ClaimPolicies.provider()));

    private record Expected(UUID player, boolean opens, boolean switchesMode) {
    }

    private static final List<Expected> MATRIX = List.of(
            new Expected(OWNER, true, true),
            new Expected(MANAGER, true, true),
            new Expected(MEMBER, true, false),
            new Expected(VISITOR, false, false));

    @Test
    void openingTheCrafterAndItsMenuFollowsOpenContainer() {
        for (Expected row : MATRIX) {
            boolean opens = mayOpen(row.player());
            assertEquals(row.opens(), opens, CLAIM.roleOf(row.player()) + " opens the Crafter");
            assertEquals(row.opens() ? CrafterControl.Route.MENU : CrafterControl.Route.VANILLA,
                    CrafterControl.route(true, true, false, true, !opens),
                    CLAIM.roleOf(row.player()) + " right-clicks the Crafter");
        }
    }

    @Test
    void switchingCompressionModeIsForOwnersManagersAndAdmins() {
        for (Expected row : MATRIX) {
            String role = CLAIM.roleOf(row.player()).name();
            assertEquals(row.switchesMode(), CrafterCompression.mayUse(Optional.of(CLAIM), row.player(), false), role);
            assertEquals(row.switchesMode() ? CrafterControl.Toggle.TURN_ON : CrafterControl.Toggle.DENIED,
                    CrafterControl.toggle(CrafterCompression.mayUse(Optional.of(CLAIM), row.player(), false), false, true, false),
                    role + " presses the toggle");
            assertEquals(true, CrafterCompression.mayUse(Optional.of(CLAIM), row.player(), true), role + " with gamecore.admin");
        }
    }

    @Test
    void outsideClaimsOnlyAnAdminSwitchesModeAndNobodyTurnsItOn() {
        assertEquals(false, CrafterCompression.mayUse(Optional.empty(), OWNER, false));
        assertEquals(true, CrafterCompression.mayUse(Optional.empty(), VISITOR, true));
        assertEquals(CrafterControl.Toggle.NO_CLAIM, CrafterControl.toggle(true, false, false, false),
                "turning on needs an active claim over the Crafter");
    }

    // The same check as CrafterControlActions#mayOpen and claim protection's right-click check.
    private boolean mayOpen(UUID player) {
        return permissions.check(ClaimAction.OPEN_CONTAINER,
                new PermissionContext(player, new ClaimPolicies.Target(CLAIM, NOW))) instanceof PermissionDecision.Allow;
    }
}
