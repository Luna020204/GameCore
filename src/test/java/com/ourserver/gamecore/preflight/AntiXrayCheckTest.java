package com.ourserver.gamecore.preflight;

import com.ourserver.gamecore.preflight.AntiXrayCheck.Dimension;
import com.ourserver.gamecore.preflight.AntiXrayCheck.Read;
import com.ourserver.gamecore.preflight.AntiXrayCheck.Settings;
import com.ourserver.gamecore.preflight.AntiXrayCheck.Unreadable;
import com.ourserver.gamecore.preflight.PreflightCheck.Finding;
import com.ourserver.gamecore.preflight.PreflightCheck.Level;
import org.bukkit.World;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** MS-109: judging Paper's anti-xray settings, without a server. */
class AntiXrayCheckTest {

    // Paper's recommended engine-mode 2 lists (docs/anti-xray.md).
    static final List<String> OVERWORLD_HIDDEN = List.of("air", "copper_ore", "deepslate_copper_ore", "raw_copper_block",
            "diamond_ore", "deepslate_diamond_ore", "gold_ore", "deepslate_gold_ore", "iron_ore", "deepslate_iron_ore",
            "raw_iron_block", "lapis_ore", "deepslate_lapis_ore", "redstone_ore", "deepslate_redstone_ore");
    static final List<String> NETHER_HIDDEN = List.of("air", "ancient_debris", "bone_block", "glowstone", "magma_block",
            "nether_bricks", "nether_gold_ore", "nether_quartz_ore", "polished_blackstone_bricks");

    private static Settings recommended(List<String> hidden, int height) {
        return new Settings(true, 2, height, 2, false, Set.copyOf(hidden), Set.of("stone", "deepslate"));
    }

    private static final Read OVERWORLD = new Read("world", Dimension.OVERWORLD, recommended(OVERWORLD_HIDDEN, 64));
    private static final Read NETHER = new Read("world_nether", Dimension.NETHER, recommended(NETHER_HIDDEN, 128));
    private static final Read END = new Read("world_the_end", Dimension.END,
            new Settings(false, 1, 64, 2, false, Set.of(), Set.of()));

    private static List<String> warnings(List<AntiXrayCheck.World> worlds, Set<String> exempt) {
        return AntiXrayCheck.run(worlds, exempt).stream().filter(f -> f.level() == Level.WARN).map(Finding::detail).toList();
    }

    @Test
    void theRecommendedSettingsHaveNoWarningsAndTheEndNeedsNone() {
        List<Finding> findings = AntiXrayCheck.run(List.of(OVERWORLD, NETHER, END), Set.of());

        assertEquals(List.of(), warnings(List.of(OVERWORLD, NETHER, END), Set.of()));
        assertEquals(List.of(
                "world: engine-mode 2, 15 hidden block types up to y 64",
                "world_nether: engine-mode 2, 9 hidden block types up to y 128",
                "world_the_end: the End has no ores to hide (anti-xray off)"),
                findings.stream().map(Finding::detail).toList());
        assertTrue(findings.stream().allMatch(f -> f.topic().equals("anti-xray")));
    }

    @Test
    void paperDefaultsAreAWarningInTheOverworldAndTheNether() {
        Settings paperDefault = new Settings(false, 1, 64, 2, false, Set.of("diamond_ore"), Set.of("stone"));

        assertEquals(List.of(
                "world: anti-xray is off, so X-ray clients see ores (anticheat.anti-xray.enabled)",
                "world_nether: anti-xray is off, so X-ray clients see ancient debris (anticheat.anti-xray.enabled)"),
                warnings(List.of(new Read("world", Dimension.OVERWORLD, paperDefault),
                        new Read("world_nether", Dimension.NETHER, paperDefault)), Set.of()));
    }

    @Test
    void engineModeOneAndUnknownModesAreWarnings() {
        Read modeOne = new Read("world", Dimension.OVERWORLD,
                new Settings(true, 1, 64, 2, false, Set.copyOf(OVERWORLD_HIDDEN), Set.of()));
        Read modeNine = new Read("world", Dimension.OVERWORLD,
                new Settings(true, 9, 64, 2, false, Set.copyOf(OVERWORLD_HIDDEN), Set.of()));
        Read modeThree = new Read("world", Dimension.OVERWORLD,
                new Settings(true, 3, 64, 2, false, Set.copyOf(OVERWORLD_HIDDEN), Set.of()));

        assertEquals(List.of("world: engine-mode 1 hides only ores enclosed by solid blocks; ores beside caves stay"
                + " visible. Use engine-mode 2"), warnings(List.of(modeOne), Set.of()));
        assertEquals(List.of("world: engine-mode 9 is not 1, 2 or 3"), warnings(List.of(modeNine), Set.of()));
        assertEquals(List.of(), warnings(List.of(modeThree), Set.of()));
    }

    @Test
    void missingOresTooLowAHeightRadiusZeroAndBypassAreNamed() {
        Set<String> hidden = new HashSet<>(OVERWORLD_HIDDEN);
        hidden.removeAll(Set.of("iron_ore", "deepslate_gold_ore"));
        Read overworld = new Read("world", Dimension.OVERWORLD, new Settings(true, 2, 63, 0, true, hidden, Set.of()));
        Read nether = new Read("world_nether", Dimension.NETHER,
                new Settings(true, 2, 127, 2, false, Set.of("nether_gold_ore"), Set.of()));

        assertEquals(List.of(
                "world: hidden-blocks lacks deepslate_gold_ore, iron_ore",
                // Paper rounds 63 down to 48.
                "world: max-block-height 48 leaves ores above it visible; use at least 64",
                "world: update-radius 0 is for testing only; use 2",
                "world: use-permission is on, so operators and players with paper.antixray.bypass see real ores",
                "world_nether: hidden-blocks lacks ancient_debris, nether_quartz_ore",
                "world_nether: max-block-height 112 leaves ores above it visible; use at least 128"),
                warnings(List.of(overworld, nether), Set.of()));
    }

    @Test
    void exemptWorldsAreReportedButNeverWarned() {
        Read spawn = new Read("spawn", Dimension.OVERWORLD, new Settings(false, 1, 64, 2, false, Set.of(), Set.of()));
        List<Finding> findings = AntiXrayCheck.run(List.of(spawn, new Unreadable("lobby", "broken")), Set.of("spawn", "lobby"));

        assertEquals(List.of(
                new Finding(Level.OK, "anti-xray", "spawn: exempt (preflight.anti-xray-exempt-worlds), anti-xray off"),
                new Finding(Level.OK, "anti-xray", "lobby: exempt (preflight.anti-xray-exempt-worlds)")), findings);
    }

    @Test
    void unreadableSettingsAreAWarning() {
        assertEquals(List.of("world: could not read Paper's anti-xray settings (no file); check them by hand"),
                warnings(List.of(new Unreadable("world", "no file")), Set.of()));
    }

    @Test
    void theWorldFileOverridesTheDefaultsKeyByKey() {
        Map<String, Object> defaults = new HashMap<>(Map.of(
                "anticheat.anti-xray.enabled", false,
                "anticheat.anti-xray.engine-mode", 1,
                "anticheat.anti-xray.max-block-height", 64,
                "anticheat.anti-xray.hidden-blocks", List.of("diamond_ore", "minecraft:Gold_Ore"),
                "anticheat.anti-xray.replacement-blocks", List.of("stone")));
        Map<String, Object> world = Map.of(
                "anticheat.anti-xray.enabled", true,
                "anticheat.anti-xray.engine-mode", 2,
                "anticheat.anti-xray.max-block-height", "default");

        Settings settings = AntiXrayCheck.resolve(defaults::get, world::get);

        assertEquals(new Settings(true, 2, 64, 2, false, Set.of("diamond_ore", "gold_ore"), Set.of("stone")), settings);
    }

    @Test
    void keysMissingEverywhereHavePaperDefaults() {
        assertEquals(new Settings(false, 1, 64, 2, false, Set.of(), Set.of()),
                AntiXrayCheck.resolve(key -> null, key -> null));
    }

    @Test
    void wrongTypesAreRefusedWithTheKey() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> AntiXrayCheck.resolve(
                key -> null, Map.<String, Object>of("anticheat.anti-xray.engine-mode", "two")::get));
        assertTrue(failure.getMessage().contains("anticheat.anti-xray.engine-mode"), failure.getMessage());
        assertThrows(IllegalArgumentException.class, () -> AntiXrayCheck.resolve(
                key -> null, Map.<String, Object>of("anticheat.anti-xray.enabled", "yes")::get));
        assertThrows(IllegalArgumentException.class, () -> AntiXrayCheck.resolve(
                key -> null, Map.<String, Object>of("anticheat.anti-xray.hidden-blocks", "diamond_ore")::get));
    }

    @Test
    void exemptWorldsMustBeAListOfNames() {
        assertEquals(Set.of(), AntiXrayCheck.exemptWorlds(null));
        assertEquals(Set.of(), AntiXrayCheck.exemptWorlds(List.of()));
        assertEquals(Set.of("spawn", "lobby"), AntiXrayCheck.exemptWorlds(List.of("spawn", " lobby ")));
        assertThrows(IllegalArgumentException.class, () -> AntiXrayCheck.exemptWorlds("spawn"));
        assertThrows(IllegalArgumentException.class, () -> AntiXrayCheck.exemptWorlds(List.of("spawn", 3)));
        assertThrows(IllegalArgumentException.class, () -> AntiXrayCheck.exemptWorlds(List.of(" ")));
    }

    @Test
    void bukkitEnvironmentsMapToDimensions() {
        assertEquals(Dimension.OVERWORLD, PreflightCommand.dimension(World.Environment.NORMAL));
        assertEquals(Dimension.NETHER, PreflightCommand.dimension(World.Environment.NETHER));
        assertEquals(Dimension.END, PreflightCommand.dimension(World.Environment.THE_END));
        assertEquals(Dimension.OVERWORLD, PreflightCommand.dimension(World.Environment.CUSTOM));
    }
}
