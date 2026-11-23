package com.ourserver.gamecore.travel;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The world border settings, saved homes, and the /home cooldown and combat block. */
class TravelRulesTest {

    private static final UUID PLAYER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final long NOW = 1_800_000_000_000L;

    @Test
    void borderSettingsDefaultToOffAndRejectBadSizes() {
        assertFalse(BorderSettings.parse(key -> null).enabled());
        BorderSettings beta = BorderSettings.parse(Map.<String, Object>of(BorderSettings.SIZE_KEY, 6000)::get);
        assertEquals(6000, beta.size());
        assertEquals(750, beta.netherSize());
        assertThrows(IllegalArgumentException.class,
                () -> BorderSettings.parse(Map.<String, Object>of(BorderSettings.SIZE_KEY, 100)::get));
        assertThrows(IllegalArgumentException.class,
                () -> BorderSettings.parse(Map.<String, Object>of(BorderSettings.SIZE_KEY, -1)::get));
        assertThrows(IllegalArgumentException.class,
                () -> BorderSettings.parse(Map.<String, Object>of(BorderSettings.SIZE_KEY, "big")::get));
    }

    @Test
    void anAreaIsInsideOnlyWhenEveryBlockIs() {
        // A 6000 border around 0.5, 0.5 spans -2999.5 .. 3000.5.
        assertTrue(BorderSettings.inside(0.5, 0.5, 6000, -2999, -2999, 2999, 2999));
        assertTrue(BorderSettings.inside(0.5, 0.5, 6000, 2968, 0, 2999, 31));
        assertFalse(BorderSettings.inside(0.5, 0.5, 6000, 2969, 0, 3000, 31), "last column crosses the edge");
        assertFalse(BorderSettings.inside(0.5, 0.5, 6000, 0, -3000, 31, -2969), "first row crosses the edge");
    }

    @Test
    void homesRoundTripAndDamagedOnesAreIgnored() {
        HomeSpot spot = new HomeSpot(WORLD, 12.5, 64, -340.25, 90f, -12.5f);
        assertEquals(Optional.of(spot), HomeSpot.decode(spot.encode()));
        assertTrue(HomeSpot.decode(null).isEmpty());
        assertTrue(HomeSpot.decode("garbage").isEmpty());
        assertTrue(HomeSpot.decode(WORLD + ";1;2;3;4").isEmpty());
        assertTrue(HomeSpot.decode("not-a-uuid;1;2;3;4;5").isEmpty());
        assertTrue(HomeSpot.decode(WORLD + ";NaN;2;3;4;5").isEmpty());
    }

    @Test
    void homeOneKeepsTheKeyFromBeforeNumberedHomes() {
        assertEquals("home", HomeCommand.keyName(1));
        assertEquals("home_2", HomeCommand.keyName(2));
        assertEquals("home_4", HomeCommand.keyName(4));
    }

    @Test
    void homeHasAMinuteCooldownAndAFightBlocksItFirst() {
        CombatTags combat = new CombatTags();
        HomeRules rules = new HomeRules(HomeSettings.parse(key -> null), combat);

        assertTrue(rules.blocked(PLAYER, NOW).isEmpty());
        rules.used(PLAYER, NOW);
        assertEquals("You can use /home again in 60 s.", rules.blocked(PLAYER, NOW).orElseThrow());
        assertEquals("You can use /home again in 1 s.", rules.blocked(PLAYER, NOW + 59_500).orElseThrow());
        assertTrue(rules.blocked(PLAYER, NOW + 60_000).isEmpty());

        combat.hit(PLAYER, NOW + 60_000);
        assertEquals("You were hit by a player. Wait 15 s before using /home.",
                rules.blocked(PLAYER, NOW + 60_000).orElseThrow());
        assertTrue(rules.blocked(PLAYER, NOW + 75_000).isEmpty());
    }

    @Test
    void claimTeleportSharesTheHomeCooldownAndNamesItself() {
        HomeRules rules = new HomeRules(HomeSettings.parse(key -> null), new CombatTags());
        rules.used(PLAYER, NOW);
        assertEquals("You can use /claim tp again in 60 s.", rules.blocked(PLAYER, NOW, "/claim tp").orElseThrow());
    }

    @Test
    void homeSettingsHaveDefaultsAndRejectBadValues() {
        assertEquals(new HomeSettings(Duration.ofSeconds(60), Duration.ofSeconds(15), 4), HomeSettings.parse(key -> null));
        assertEquals(new HomeSettings(Duration.ZERO, Duration.ofSeconds(5), 8), HomeSettings.parse(Map.<String, Object>of(
                HomeSettings.COOLDOWN_KEY, 0, HomeSettings.COMBAT_KEY, 5, HomeSettings.MAX_HOMES_KEY, 8)::get));
        assertThrows(IllegalArgumentException.class, () -> HomeSettings.parse(Map.<String, Object>of(
                HomeSettings.MAX_HOMES_KEY, 0)::get));
        assertThrows(IllegalArgumentException.class, () -> HomeSettings.parse(Map.<String, Object>of(
                HomeSettings.MAX_HOMES_KEY, 21)::get));
        assertThrows(IllegalArgumentException.class, () -> HomeSettings.parse(Map.<String, Object>of(
                HomeSettings.COOLDOWN_KEY, -1)::get));
        assertThrows(IllegalArgumentException.class, () -> HomeSettings.parse(Map.<String, Object>of(
                HomeSettings.COMBAT_KEY, "soon")::get));
    }
}
