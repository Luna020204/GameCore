package com.ourserver.gamecore.preflight;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Reads Paper's anti-xray settings for {@link AntiXrayCheck} (MS-109). Only reads: Paper owns these
 * files and GameCore never writes them.
 *
 * <ul>
 *   <li>{@code config/paper-world-defaults.yml}: the settings every world starts with.</li>
 *   <li>{@code world/dimensions/<namespace>/<key>/paper-world.yml}: one world's overrides. Paper
 *       creates it for every world, with only the keys that differ from the defaults.</li>
 * </ul>
 */
final class PaperAntiXrayConfig {

    private PaperAntiXrayConfig() {
    }

    /**
     * One world's effective settings, or why they could not be read.
     *
     * @param defaultsCandidates where {@code paper-world-defaults.yml} may be; the first that exists is used
     * @param worldCandidates    where this world's {@code paper-world.yml} may be; the first that exists is used
     */
    static AntiXrayCheck.World read(String world, AntiXrayCheck.Dimension dimension, List<Path> defaultsCandidates,
                                    List<Path> worldCandidates) {
        Optional<Path> defaultsFile = firstFile(defaultsCandidates);
        if (defaultsFile.isEmpty()) {
            return new AntiXrayCheck.Unreadable(world, "no paper-world-defaults.yml at " + describe(defaultsCandidates));
        }
        Optional<Path> worldFile = firstFile(worldCandidates);
        if (worldFile.isEmpty()) {
            return new AntiXrayCheck.Unreadable(world, "no paper-world.yml for this world at " + describe(worldCandidates));
        }
        try {
            YamlConfiguration defaults = load(defaultsFile.get());
            YamlConfiguration own = load(worldFile.get());
            return new AntiXrayCheck.Read(world, dimension, AntiXrayCheck.resolve(defaults::get, own::get));
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException e) {
            return new AntiXrayCheck.Unreadable(world, e.getMessage() == null ? e.getClass().getSimpleName()
                    : firstLine(e.getMessage()));
        }
    }

    private static YamlConfiguration load(Path file) throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(Files.readString(file));
        } catch (InvalidConfigurationException e) {
            throw new InvalidConfigurationException(file.getFileName() + " is not valid YAML", e);
        }
        return yaml;
    }

    private static Optional<Path> firstFile(List<Path> candidates) {
        return candidates.stream().filter(Files::isRegularFile).findFirst();
    }

    private static String describe(List<Path> candidates) {
        return candidates.isEmpty() ? "(nowhere to look)" : candidates.getFirst().toString();
    }

    private static String firstLine(String message) {
        int end = message.indexOf('\n');
        return end < 0 ? message : message.substring(0, end);
    }
}
