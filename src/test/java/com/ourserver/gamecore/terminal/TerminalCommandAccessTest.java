package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.claims.ClaimRole;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static com.ourserver.gamecore.terminal.TerminalCommand.Change.OPERATE;
import static com.ourserver.gamecore.terminal.TerminalCommand.Change.OWNER;
import static com.ourserver.gamecore.terminal.TerminalCommand.Change.RECIPIENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalCommandAccessTest {

    @Test
    void claimOwnerCanOperateTerminalAndChangeRecipientWithoutHavingPlacedIt() {
        assertTrue(TerminalCommand.mayChange(Optional.of(ClaimRole.OWNER), false, OPERATE));
        assertTrue(TerminalCommand.mayChange(Optional.of(ClaimRole.OWNER), false, RECIPIENT));
    }

    @Test
    void managerCanOperateTerminalButCannotRedirectThePayout() {
        assertTrue(TerminalCommand.mayChange(Optional.of(ClaimRole.MANAGER), false, OPERATE));
        assertFalse(TerminalCommand.mayChange(Optional.of(ClaimRole.MANAGER), true, RECIPIENT));
    }

    @Test
    void claimingTheLandPreventsExistingRegisteredOwnersFromBypassingClaimRoles() {
        for (ClaimRole role : new ClaimRole[]{ClaimRole.MEMBER, ClaimRole.VISITOR}) {
            assertFalse(TerminalCommand.mayChange(Optional.of(role), true, OPERATE));
            assertFalse(TerminalCommand.mayChange(Optional.of(role), true, RECIPIENT));
        }
    }

    @Test
    void registeredOwnerAndAdminKeepTheirRightsOutsideActiveClaims() {
        assertTrue(TerminalCommand.mayChange(Optional.empty(), true, OPERATE));
        assertTrue(TerminalCommand.mayChange(Optional.empty(), true, RECIPIENT));
        assertFalse(TerminalCommand.mayChange(Optional.empty(), false, OPERATE));
        assertFalse(TerminalCommand.mayChange(Optional.empty(), false, RECIPIENT));
    }

    @Test
    void onlyTheCurrentClaimOwnerCanTransferTerminalRegistration() {
        assertTrue(TerminalCommand.mayChange(Optional.of(ClaimRole.OWNER), false, OWNER));
        assertFalse(TerminalCommand.mayChange(Optional.of(ClaimRole.MANAGER), true, OWNER));
        assertFalse(TerminalCommand.mayChange(Optional.of(ClaimRole.MEMBER), true, OWNER));
        assertFalse(TerminalCommand.mayChange(Optional.of(ClaimRole.VISITOR), true, OWNER));
        assertFalse(TerminalCommand.mayChange(Optional.empty(), true, OWNER));
    }

    @Test
    void transferringRegistrationDoesNotChangeWhoGetsPaid() {
        TerminalBlockData before = TerminalBlockData.placedBy(UUID.randomUUID(), 1234);
        UUID newOwner = UUID.randomUUID();

        TerminalBlockData after = before.withRegisteredOwner(newOwner);

        assertEquals(newOwner, after.registeredOwner());
        assertEquals(before.payoutRecipient(), after.payoutRecipient());
        assertEquals(before.terminalId(), after.terminalId());
        assertEquals(before.placedAt(), after.placedAt());
    }
}
