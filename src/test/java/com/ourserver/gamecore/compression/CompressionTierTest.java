package com.ourserver.gamecore.compression;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompressionTierTest {

    @Test
    void tierOneIsFiveHundredSeventySixRawItems() {
        assertEquals(576L, CompressionTier.TIER_1.rawAmount());
    }

    @Test
    void tierTwoIsFiveHundredSeventySixTierOneItems() {
        assertEquals(576, CompressionTier.TIER_2.inputAmount());
        assertEquals(331_776L, CompressionTier.TIER_2.rawAmount());
    }

    @Test
    void tierThreeIsFourTierTwoItemsAndABossMaterial() {
        assertEquals(4, CompressionTier.TIER_3.inputAmount());
        assertTrue(CompressionTier.TIER_3.requiresBossMaterial());
        assertEquals(1_327_104L, CompressionTier.TIER_3.rawAmount());
    }

    @Test
    void onlyTierThreeNeedsABossMaterial() {
        assertFalse(CompressionTier.TIER_1.requiresBossMaterial());
        assertFalse(CompressionTier.TIER_2.requiresBossMaterial());
    }

    @Test
    void onlyTierOneIsEnabled() {
        List<CompressionTier> enabled = Arrays.stream(CompressionTier.values())
                .filter(CompressionTier::isEnabled)
                .toList();

        assertEquals(List.of(CompressionTier.TIER_1), enabled);
    }

    @Test
    void levelsRunFromOneToThreeInOrder() {
        CompressionTier[] tiers = CompressionTier.values();

        assertEquals(3, tiers.length);
        for (int i = 0; i < tiers.length; i++) {
            assertEquals(i + 1, tiers[i].level());
        }
    }

    @Test
    void eachTierIsMadeFromTheTierBelow() {
        assertNull(CompressionTier.TIER_1.previous());
        assertSame(CompressionTier.TIER_1, CompressionTier.TIER_2.previous());
        assertSame(CompressionTier.TIER_2, CompressionTier.TIER_3.previous());
    }

    @Test
    void rawAmountIsInputTimesRawAmountOfTheTierBelow() {
        for (CompressionTier tier : CompressionTier.values()) {
            CompressionTier previous = tier.previous();
            long expected = previous == null ? tier.inputAmount() : tier.inputAmount() * previous.rawAmount();

            assertEquals(expected, tier.rawAmount(), tier.name());
        }
    }
}
