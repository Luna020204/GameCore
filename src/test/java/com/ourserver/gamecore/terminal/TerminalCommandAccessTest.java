package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.claims.ClaimRole;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalCommandAccessTest {

    @Test
    void claimOwnerCanOperateTerminalAndChangeRecipientWithoutHavingPlacedIt() {
        assertTrue(TerminalCommand.mayChange(Optional.of(ClaimRole.OWNER), false, false));
        assertTrue(TerminalCommand.mayChange(Optional.of(ClaimRole.OWNER), false, true));
    }

    @Test
    void managerCanOperateTerminalButCannotRedirectThePayout() {
        assertTrue(TerminalCommand.mayChange(Optional.of(ClaimRole.MANAGER), false, false));
        assertFalse(TerminalCommand.mayChange(Optional.of(ClaimRole.MANAGER), true, true));
    }

    @Test
    void claimingTheLandPreventsExistingRegisteredOwnersFromBypassingClaimRoles() {
        for (ClaimRole role : new ClaimRole[]{ClaimRole.MEMBER, ClaimRole.VISITOR}) {
            assertFalse(TerminalCommand.mayChange(Optional.of(role), true, false));
            assertFalse(TerminalCommand.mayChange(Optional.of(role), true, true));
        }
    }

    @Test
    void registeredOwnerAndAdminKeepTheirRightsOutsideActiveClaims() {
        assertTrue(TerminalCommand.mayChange(Optional.empty(), true, false));
        assertTrue(TerminalCommand.mayChange(Optional.empty(), true, true));
        assertFalse(TerminalCommand.mayChange(Optional.empty(), false, false));
        assertFalse(TerminalCommand.mayChange(Optional.empty(), false, true));
    }
}
