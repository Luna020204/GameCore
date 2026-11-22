package com.ourserver.gamecore.preflight;

import com.ourserver.gamecore.economy.MarketResource;
import com.ourserver.gamecore.preflight.PreflightCheck.Finding;
import com.ourserver.gamecore.preflight.PreflightCheck.Inputs;
import com.ourserver.gamecore.preflight.PreflightCheck.Level;
import com.ourserver.gamecore.preflight.PreflightCheck.WorldRules;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The beta set-up check (GDD 10.1), without a server. */
class PreflightCheckTest {

    private static final Set<MarketResource> ALL = EnumSet.allOf(MarketResource.class);
    private static final List<WorldRules> GOOD_WORLDS = List.of(new WorldRules("world", false, true));

    private static Inputs good() {
        return new Inputs(ALL, false, Optional.of(Duration.ofMinutes(60)), Optional.of(Duration.ofMinutes(10)), false,
                GOOD_WORLDS);
    }

    private static List<String> warnings(Inputs inputs) {
        return PreflightCheck.run(inputs).stream().filter(f -> f.level() == Level.WARN)
                .map(f -> f.topic() + ": " + f.detail()).toList();
    }

    @Test
    void aWellSetUpServerHasNoWarnings() {
        assertEquals(List.of(), warnings(good()));
    }

    @Test
    void aMissingPriceCurveIsNamed() {
        Inputs inputs = new Inputs(Set.of(MarketResource.IRON), false, Optional.of(Duration.ofMinutes(60)),
                Optional.empty(), false, GOOD_WORLDS);

        assertEquals(List.of(
                "market: gold has no price curve, so /sell and terminals will not buy it (market.resources)",
                "market: bone_meal has no price curve, so /sell and terminals will not buy it (market.resources)"),
                warnings(inputs));
    }

    @Test
    void stoppedAutoSellDebugCommandsAndWorldRulesAreWarnings() {
        Inputs inputs = new Inputs(ALL, true, Optional.of(Duration.ofMinutes(60)), Optional.empty(), true,
                List.of(new WorldRules("world", true, false), new WorldRules("world_nether", false, true)));

        assertEquals(List.of(
                "auto-sell: Auto-Sell Terminals are stopped (/gcadmin autosell resume)",
                "debug: item test commands are on (debug.item-test-commands); turn them off for players",
                "rules: world: keepInventory is on, but players must drop everything on death (GDD 2.2)",
                "rules: world: PvP is off, but the beta allows PvP everywhere (GDD 2.2)"), warnings(inputs));
    }

    @Test
    void backupsMustBeOnAndRecent() {
        Inputs off = new Inputs(ALL, false, Optional.empty(), Optional.empty(), false, GOOD_WORLDS);
        Inputs stale = new Inputs(ALL, false, Optional.of(Duration.ofMinutes(60)), Optional.of(Duration.ofMinutes(121)),
                false, GOOD_WORLDS);
        Inputs justTwoIntervals = new Inputs(ALL, false, Optional.of(Duration.ofMinutes(60)),
                Optional.of(Duration.ofMinutes(120)), false, GOOD_WORLDS);

        assertEquals(List.of("backups: scheduled backups are off (database.backup.interval-minutes: 0)"), warnings(off));
        assertEquals(List.of("backups: the newest copy is 121 min old, but one is due every 60 min"), warnings(stale));
        assertEquals(List.of(), warnings(justTwoIntervals));
        assertTrue(PreflightCheck.run(new Inputs(ALL, false, Optional.of(Duration.ofMinutes(60)), Optional.empty(), false,
                GOOD_WORLDS)).contains(new Finding(Level.OK, "backups", "every 60 min; no copy yet")));
    }

    @Test
    void noLoadedWorldIsAWarning() {
        Inputs inputs = new Inputs(ALL, false, Optional.of(Duration.ofMinutes(60)), Optional.empty(), false, List.of());

        assertEquals(List.of("worlds: no world is loaded"), warnings(inputs));
    }

    @Test
    void theReportListsEveryFindingWithItsLevel() {
        List<Finding> findings = List.of(new Finding(Level.OK, "debug", "item test commands are off"),
                new Finding(Level.WARN, "rules", "world: PvP is off"));

        assertEquals(List.of("Beta check: 1 warning(s)", "  ok   debug: item test commands are off",
                        "  WARN rules: world: PvP is off"),
                List.of(PlainTextComponentSerializer.plainText().serialize(PreflightCommand.report(findings)).split("\n")));
        assertEquals("Beta check: everything is set up", PlainTextComponentSerializer.plainText()
                .serialize(PreflightCommand.report(PreflightCheck.run(good()))).split("\n")[0]);
    }
}
