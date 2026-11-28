package com.ourserver.gamecore.quarry;

import com.ourserver.gamecore.economy.MarketResource;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.PriceCurve;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The quarry's gems: chances, rolls rarest first, and fixed prices. */
class QuarrySettingsTest {

    private static final QuarrySettings DEFAULTS = QuarrySettings.parse(key -> null);

    @Test
    void defaultsAreRareAndDearer() {
        assertTrue(DEFAULTS.enabled());
        assertEquals(200, DEFAULTS.size());
        assertEquals(300, DEFAULTS.regrow().toSeconds());
        assertEquals(Money.ofMinor(3_000), DEFAULTS.gems().get(QuarryGems.QUARTZ).price());
        assertEquals(Money.ofMinor(200_000), DEFAULTS.gems().get(QuarryGems.FLUXITE).price());
        QuarryGems[] gems = QuarryGems.values();
        for (int i = 1; i < gems.length; i++) {
            QuarrySettings.Rule commoner = DEFAULTS.gems().get(gems[i - 1]);
            QuarrySettings.Rule rarer = DEFAULTS.gems().get(gems[i]);
            assertTrue(rarer.chancePercent().compareTo(commoner.chancePercent()) < 0, gems[i].id());
            assertTrue(rarer.price().minor() > commoner.price().minor(), gems[i].id());
        }
    }

    @Test
    void eachRollGivesAtMostOneGemRarestFirst() {
        // Rarest slice first: fluxite [0, 0.001%), prismarine next, then amethyst, then quartz.
        assertEquals(Optional.of(QuarryGems.FLUXITE), DEFAULTS.roll(0.0));
        assertEquals(Optional.of(QuarryGems.FLUXITE), DEFAULTS.roll(0.0000099));
        assertEquals(Optional.of(QuarryGems.PRISMARINE), DEFAULTS.roll(0.00001));
        assertEquals(Optional.of(QuarryGems.AMETHYST), DEFAULTS.roll(0.0001));
        assertEquals(Optional.of(QuarryGems.QUARTZ), DEFAULTS.roll(0.001));
        assertEquals(Optional.empty(), DEFAULTS.roll(0.00139));
        assertEquals(Optional.empty(), DEFAULTS.roll(0.5));
    }

    @Test
    void gemsSellAtTheSamePriceWhateverWasSold() {
        PriceCurve quartz = DEFAULTS.curves().get(MarketResource.block("quartz_gem"));
        assertEquals(0, new BigDecimal("3000").compareTo(quartz.priceAt(0)));
        assertEquals(0, new BigDecimal("3000").compareTo(quartz.priceAt(1_000_000)));
        assertEquals(4, DEFAULTS.curves().size());
    }

    @Test
    void configChangesChancesAndPricesAndRefusesNonsense() {
        QuarrySettings sure = QuarrySettings.parse(Map.<String, Object>of("quarry.gems.quartz_gem.chance-percent", 100,
                "quarry.gems.amethyst_gem.chance-percent", 0, "quarry.gems.prismarine_gem.chance-percent", 0,
                "quarry.gems.fluxite.chance-percent", 0, "quarry.gems.quartz_gem.price", 12.5)::get);
        assertEquals(Optional.of(QuarryGems.QUARTZ), sure.roll(0.999));
        assertEquals(Money.ofMinor(1_250), sure.gems().get(QuarryGems.QUARTZ).price());
        assertThrows(IllegalArgumentException.class,
                () -> QuarrySettings.parse(Map.<String, Object>of("quarry.gems.quartz_gem.chance-percent", 150)::get));
        assertThrows(IllegalArgumentException.class, () -> QuarrySettings.parse(Map.<String, Object>of("quarry.size", 10)::get));
        assertEquals(false, QuarrySettings.parse(Map.<String, Object>of("quarry.enabled", false)::get).enabled());
    }

    @Test
    void gemIdsAreDistinctAndFitTheSalesTable() {
        Set<String> ids = new HashSet<>();
        for (QuarryGems gem : QuarryGems.values()) {
            assertTrue(ids.add(gem.id()));
            assertTrue(gem.id().matches("[a-z_]{1,32}"), gem.id());
        }
    }
}
