package com.ourserver.gamecore.rtp;

import com.ourserver.gamecore.travel.CombatTags;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where /rtp tries, what is safe, and the cooldown and combat tag, without a server. */
class RtpRulesTest {

    private static final RtpSettings DEFAULTS = RtpSettings.parse(key -> null);
    private static final UUID PLAYER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final long NOW = 1_800_000_000_000L;

    @Test
    void picksStayInTheRingAndSpreadAround() {
        Random random = new Random(42);
        int[] quadrants = new int[4];
        for (int i = 0; i < 10_000; i++) {
            int[] p = RtpRules.pick(DEFAULTS, 100, -200, random);
            double distance = Math.hypot(p[0] - 100, p[1] + 200);
            assertTrue(distance >= 999 && distance <= 5001, "distance " + distance);
            quadrants[(p[0] >= 100 ? 0 : 1) + (p[1] >= -200 ? 0 : 2)]++;
        }
        for (int count : quadrants) {
            assertTrue(count > 2_000, "uneven spread: " + java.util.Arrays.toString(quadrants));
        }
    }

    @Test
    void onlySolidHarmlessGroundWithRoomAboveIsSafe() {
        assertTrue(RtpRules.safe("GRASS_BLOCK", true, true, true));
        assertTrue(RtpRules.safe("SAND", true, true, true));
        assertFalse(RtpRules.safe("WATER", false, true, true));
        assertFalse(RtpRules.safe("MAGMA_BLOCK", true, true, true));
        assertFalse(RtpRules.safe("CACTUS", true, true, true));
        assertFalse(RtpRules.safe("OAK_LEAVES", true, true, true));
        assertFalse(RtpRules.safe("ICE", true, true, true));
        assertFalse(RtpRules.safe("STONE", true, false, true), "feet blocked");
        assertFalse(RtpRules.safe("STONE", true, true, false), "head blocked");
    }

    @Test
    void theCooldownCountsDownFromAUse() {
        RtpRules rules = new RtpRules(DEFAULTS, new CombatTags());

        assertTrue(rules.blocked(PLAYER, NOW).isEmpty());
        rules.used(PLAYER, NOW);
        assertEquals("You can use /rtp again in 10 min 0 s.", rules.blocked(PLAYER, NOW).orElseThrow());
        assertEquals("You can use /rtp again in 30 s.", rules.blocked(PLAYER, NOW + 570_000).orElseThrow());
        assertTrue(rules.blocked(PLAYER, NOW + 600_000).isEmpty());
    }

    @Test
    void aRecentHitBlocksTheTeleportFirst() {
        CombatTags combat = new CombatTags();
        RtpRules rules = new RtpRules(DEFAULTS, combat);
        combat.hit(PLAYER, NOW);

        assertEquals("You were hit by a player. Wait 15 s before using /rtp.", rules.blocked(PLAYER, NOW).orElseThrow());
        assertEquals("You were hit by a player. Wait 1 s before using /rtp.", rules.blocked(PLAYER, NOW + 14_500).orElseThrow());
        assertTrue(rules.blocked(PLAYER, NOW + 15_000).isEmpty());
    }

    @Test
    void theWorldBorderShrinksTheFarthestDistance() {
        assertEquals(2968, RtpRules.effectiveMax(DEFAULTS, 6000));
        assertEquals(5000, RtpRules.effectiveMax(DEFAULTS, 59_999_968), "no border: the configured maximum");
        assertEquals(0, RtpRules.effectiveMax(DEFAULTS, 32));
    }

    @Test
    void picksWithinAShrunkRingStayInside() {
        Random random = new Random(7);
        for (int i = 0; i < 10_000; i++) {
            int[] p = RtpRules.pick(1000, 2968, 0, 0, random);
            assertTrue(Math.abs(p[0]) <= 2968 && Math.abs(p[1]) <= 2968, p[0] + ", " + p[1]);
        }
    }

    @Test
    void settingsHaveDefaultsAndRejectBadValues() {
        assertEquals(new RtpSettings(1000, 5000, Duration.ofMinutes(10), Duration.ofSeconds(15)), DEFAULTS);
        assertEquals(new RtpSettings(500, 2000, Duration.ZERO, Duration.ofSeconds(5)), RtpSettings.parse(Map.<String, Object>of(
                RtpSettings.MIN_RADIUS_KEY, 500, RtpSettings.MAX_RADIUS_KEY, 2000,
                RtpSettings.COOLDOWN_KEY, 0, RtpSettings.COMBAT_KEY, 5)::get));
        assertThrows(IllegalArgumentException.class, () -> RtpSettings.parse(Map.<String, Object>of(
                RtpSettings.MIN_RADIUS_KEY, 3000, RtpSettings.MAX_RADIUS_KEY, 2000)::get));
        assertThrows(IllegalArgumentException.class, () -> RtpSettings.parse(Map.<String, Object>of(
                RtpSettings.COOLDOWN_KEY, "ten")::get));
        assertThrows(IllegalArgumentException.class, () -> RtpSettings.parse(Map.<String, Object>of(
                RtpSettings.COOLDOWN_KEY, -1)::get));
    }
}
