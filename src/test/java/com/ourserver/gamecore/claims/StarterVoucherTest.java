package com.ourserver.gamecore.claims;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The area a voucher proposes when nothing is selected. */
class StarterVoucherTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000001");

    @Test
    void theProposedAreaIsTheLargestStarterClaimAroundThePlayer() {
        ClaimArea area = StarterVoucher.around(WORLD, 100, -50);

        assertEquals(new ClaimArea(WORLD, 84, -66, 115, -35), area);
        assertEquals(32, area.width());
        assertEquals(32, area.length());
        assertEquals(ClaimService.STARTER_MAX_AREA, area.area());
    }

    @Test
    void theVoucherIsAPaperWithItsOwnId() {
        assertEquals("starter_claim_voucher", StarterVoucher.DEFINITION.id());
        assertEquals(org.bukkit.Material.PAPER, StarterVoucher.DEFINITION.baseMaterial());
    }
}
