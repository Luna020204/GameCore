package com.ourserver.gamecore.preflight;

import com.ourserver.gamecore.preflight.AntiXrayCheck.Dimension;
import com.ourserver.gamecore.preflight.AntiXrayCheck.Read;
import com.ourserver.gamecore.preflight.AntiXrayCheck.Unreadable;
import com.ourserver.gamecore.preflight.PreflightCheck.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** MS-109: reading Paper's anti-xray files from a server folder laid out like Paper 26.3's. */
class PaperAntiXrayConfigTest {

    // The anti-xray block Paper 26.3 writes on first start (anti-xray off, engine-mode 1).
    private static final String PAPER_DEFAULT = """
            _version: 31
            anticheat:
              anti-xray:
                enabled: false
                engine-mode: 1
                hidden-blocks:
                - copper_ore
                - diamond_ore
                - chest
                lava-obscures: false
                max-block-height: 64
                replacement-blocks:
                - stone
                - oak_planks
                - deepslate
                update-radius: 2
                use-permission: false
            chunks:
              auto-save-interval: default
            """;
    private static final String EMPTY_WORLD = """
            # This is a world configuration file for Paper.
            _version: 31
            """;
    // The files staged for the rollout (docs/anti-xray.md). Gradle runs tests in the project folder.
    private static final Path STAGED = Path.of("docs", "anti-xray");

    @TempDir
    Path server;

    @Test
    void paperDefaultsAreReadAsAntiXrayOff() throws Exception {
        Path defaults = write("config/paper-world-defaults.yml", PAPER_DEFAULT);
        Path world = write("world/dimensions/minecraft/overworld/paper-world.yml", EMPTY_WORLD);

        Read read = assertInstanceOf(Read.class,
                PaperAntiXrayConfig.read("world", Dimension.OVERWORLD, List.of(defaults), List.of(world)));

        assertFalse(read.settings().enabled());
        assertEquals(1, read.settings().engineMode());
        assertEquals(Set.of("copper_ore", "diamond_ore", "chest"), read.settings().hiddenBlocks());
    }

    @Test
    void theStagedFilesProtectTheOverworldAndTheNetherWithoutWarnings() throws Exception {
        Path defaults = write("config/paper-world-defaults.yml", PAPER_DEFAULT.replace(
                PAPER_DEFAULT.substring(PAPER_DEFAULT.indexOf("anticheat:"), PAPER_DEFAULT.indexOf("chunks:")),
                Files.readString(STAGED.resolve("paper-world-defaults.anti-xray.yml"))));
        Path overworld = write("world/dimensions/minecraft/overworld/paper-world.yml", EMPTY_WORLD);
        Path nether = write("world/dimensions/minecraft/the_nether/paper-world.yml",
                EMPTY_WORLD + Files.readString(STAGED.resolve("the_nether.paper-world.anti-xray.yml")));
        Path end = write("world/dimensions/minecraft/the_end/paper-world.yml",
                EMPTY_WORLD + Files.readString(STAGED.resolve("the_end.paper-world.anti-xray.yml")));

        List<AntiXrayCheck.World> worlds = List.of(
                PaperAntiXrayConfig.read("world", Dimension.OVERWORLD, List.of(defaults), List.of(overworld)),
                PaperAntiXrayConfig.read("world_nether", Dimension.NETHER, List.of(defaults), List.of(nether)),
                PaperAntiXrayConfig.read("world_the_end", Dimension.END, List.of(defaults), List.of(end)));

        assertTrue(AntiXrayCheck.run(worlds, Set.of()).stream().allMatch(f -> f.level() == Level.OK),
                AntiXrayCheck.run(worlds, Set.of()).toString());
        Read overworldRead = (Read) worlds.get(0);
        Read netherRead = (Read) worlds.get(1);
        Read endRead = (Read) worlds.get(2);
        assertEquals(2, overworldRead.settings().engineMode());
        assertEquals(64, overworldRead.settings().maxBlockHeight());
        assertTrue(overworldRead.settings().replacementBlocks().contains("chest"));
        assertEquals(128, netherRead.settings().maxBlockHeight());
        assertTrue(netherRead.settings().hiddenBlocks().contains("ancient_debris"));
        assertFalse(endRead.settings().enabled());
    }

    @Test
    void theFirstExistingCandidateIsUsed() throws Exception {
        Path defaults = write("config/paper-world-defaults.yml", PAPER_DEFAULT);
        Path world = write("world/dimensions/minecraft/overworld/paper-world.yml",
                EMPTY_WORLD + "anticheat:\n  anti-xray:\n    enabled: true\n    engine-mode: 2\n");

        Read read = assertInstanceOf(Read.class, PaperAntiXrayConfig.read("world", Dimension.OVERWORLD,
                List.of(server.resolve("missing/paper-world-defaults.yml"), defaults),
                List.of(server.resolve("world/paper-world.yml"), world)));

        assertTrue(read.settings().enabled());
        assertEquals(2, read.settings().engineMode());
    }

    @Test
    void missingFilesBrokenYamlAndWrongTypesAreUnreadable() throws Exception {
        Path defaults = write("config/paper-world-defaults.yml", PAPER_DEFAULT);
        Path world = write("world/dimensions/minecraft/overworld/paper-world.yml", EMPTY_WORLD);
        Path broken = write("broken/paper-world.yml", "anticheat:\n  anti-xray: [unclosed\n");
        Path wrongType = write("typed/paper-world.yml", "anticheat:\n  anti-xray:\n    engine-mode: two\n");

        Unreadable noDefaults = assertInstanceOf(Unreadable.class, PaperAntiXrayConfig.read("world", Dimension.OVERWORLD,
                List.of(server.resolve("nope.yml")), List.of(world)));
        assertTrue(noDefaults.reason().startsWith("no paper-world-defaults.yml at "), noDefaults.reason());
        Unreadable noWorld = assertInstanceOf(Unreadable.class, PaperAntiXrayConfig.read("world", Dimension.OVERWORLD,
                List.of(defaults), List.of(server.resolve("nope.yml"))));
        assertTrue(noWorld.reason().startsWith("no paper-world.yml for this world at "), noWorld.reason());
        Unreadable notYaml = assertInstanceOf(Unreadable.class, PaperAntiXrayConfig.read("world", Dimension.OVERWORLD,
                List.of(defaults), List.of(broken)));
        assertEquals("paper-world.yml is not valid YAML", notYaml.reason());
        Unreadable typed = assertInstanceOf(Unreadable.class, PaperAntiXrayConfig.read("world", Dimension.OVERWORLD,
                List.of(defaults), List.of(wrongType)));
        assertTrue(typed.reason().contains("anticheat.anti-xray.engine-mode"), typed.reason());
    }

    private Path write(String relative, String text) throws Exception {
        Path file = server.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        return file;
    }
}
