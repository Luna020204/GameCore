package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.claims.ActiveClaim;
import com.ourserver.gamecore.claims.Claim;
import com.ourserver.gamecore.claims.ClaimArea;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GDD 4.4: a terminal sells only while the claim it was placed in is active. */
class TerminalClaimBindingTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID OWNER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final ClaimArea GROUND = ClaimArea.between(WORLD, 0, 0, 15, 15);

    private static ActiveClaim claim(UUID id, long createdAt, long expiresAt) {
        return new ActiveClaim(new Claim(id, OWNER, GROUND, createdAt, expiresAt), Map.of());
    }

    @Test
    void aTerminalPlacedInAClaimBelongsToIt() {
        ActiveClaim active = claim(UUID.randomUUID(), 1_000, 2_000);

        assertEquals(active.claim().claimId(), TerminalClaimBinding.at(Optional.of(active)).claimId());
        assertEquals(TerminalClaimBinding.unclaimed(), TerminalClaimBinding.at(Optional.empty()));
    }

    @Test
    void itSellsUntilTheClaimExpires() {
        ActiveClaim active = claim(UUID.randomUUID(), 1_000, 2_000);
        TerminalClaimBinding binding = TerminalClaimBinding.at(Optional.of(active));

        assertTrue(binding.allowsSelling(Optional.of(active), 1_999));
        assertFalse(binding.allowsSelling(Optional.of(active), 2_000));
        assertFalse(binding.allowsSelling(Optional.empty(), 1_500));
    }

    @Test
    void aNewClaimOverTheSameGroundDoesNotRestoreIt() {
        ActiveClaim old = claim(UUID.randomUUID(), 1_000, 2_000);
        ActiveClaim newer = claim(UUID.randomUUID(), 3_000, 9_000);
        TerminalClaimBinding binding = TerminalClaimBinding.at(Optional.of(old));

        assertFalse(binding.allowsSelling(Optional.of(newer), 4_000));
    }

    @Test
    void aTerminalOutsideAnyClaimAlwaysSells() {
        assertTrue(TerminalClaimBinding.unclaimed().allowsSelling(Optional.empty(), Long.MAX_VALUE));
    }

    @Test
    void storedValuesRoundTripAndBadOnesAreUnread() {
        TerminalClaimBinding bound = new TerminalClaimBinding(UUID.randomUUID());

        assertEquals(Optional.of(bound), TerminalClaimBinding.decode(bound.encode()));
        assertEquals(Optional.of(TerminalClaimBinding.unclaimed()),
                TerminalClaimBinding.decode(TerminalClaimBinding.unclaimed().encode()));
        assertEquals(Optional.empty(), TerminalClaimBinding.decode(null));
        assertEquals(Optional.empty(), TerminalClaimBinding.decode("not-a-uuid"));
        assertEquals(Optional.empty(), TerminalClaimBinding.decode("1-1-1-1-1"));
    }
}
