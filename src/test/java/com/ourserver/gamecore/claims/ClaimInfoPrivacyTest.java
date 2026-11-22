package com.ourserver.gamecore.claims;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GDD 1.3: visitors learn only that land is protected; details go to members and admins. */
class ClaimInfoPrivacyTest {

    @Test
    void ownerManagerAndMemberSeeDetails() {
        assertTrue(ClaimCommand.seesDetails(ClaimRole.OWNER, false));
        assertTrue(ClaimCommand.seesDetails(ClaimRole.MANAGER, false));
        assertTrue(ClaimCommand.seesDetails(ClaimRole.MEMBER, false));
    }

    @Test
    void aVisitorSeesOnlyThatTheLandIsProtectedUnlessAdmin() {
        assertFalse(ClaimCommand.seesDetails(ClaimRole.VISITOR, false));
        assertTrue(ClaimCommand.seesDetails(ClaimRole.VISITOR, true));
    }

    @Test
    void theVisitorMessageNamesNoOwnerTimeOrSize() {
        String text = PlainTextComponentSerializer.plainText().serialize(ClaimCommand.PROTECTED_ONLY);

        assertEquals("This land is claimed and protected.\nOnly its owner and members can see its details.", text);
    }
}
