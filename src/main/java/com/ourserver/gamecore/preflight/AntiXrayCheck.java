package com.ourserver.gamecore.preflight;

import com.ourserver.gamecore.preflight.PreflightCheck.Finding;
import com.ourserver.gamecore.preflight.PreflightCheck.Level;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * MS-109: whether Paper's built-in anti-xray ({@code anticheat.anti-xray} in Paper's world settings)
 * protects each world. Pure Java: {@link PaperAntiXrayConfig} reads Paper's files, and this class only
 * judges the values. Paper applies these settings at startup, so the check reads what the files say;
 * a change takes effect after a restart.
 *
 * <p>What it expects (docs/anti-xray.md): in the overworld and the nether, anti-xray on with
 * engine-mode 2 or 3, the valuable ores in {@code hidden-blocks}, and {@code max-block-height} high
 * enough to cover where those ores generate. The End has no ores, so it is never a warning. Worlds an
 * operator lists in {@code preflight.anti-xray-exempt-worlds} (a spawn island without ores, say) are
 * reported but never warned about.
 */
final class AntiXrayCheck {

    static final String TOPIC = "anti-xray";
    static final String PREFIX = "anticheat.anti-xray.";

    /** Ores the overworld must hide: the ores of Paper's recommended engine-mode 2 list. */
    static final Set<String> OVERWORLD_ORES = Set.of(
            "copper_ore", "deepslate_copper_ore", "diamond_ore", "deepslate_diamond_ore",
            "gold_ore", "deepslate_gold_ore", "iron_ore", "deepslate_iron_ore",
            "lapis_ore", "deepslate_lapis_ore", "redstone_ore", "deepslate_redstone_ore");
    /** Ores the nether must hide. Ancient debris generates up to y 119. */
    static final Set<String> NETHER_ORES = Set.of("ancient_debris", "nether_gold_ore", "nether_quartz_ore");
    /** Lowest {@code max-block-height} that covers the protected ores: deepslate and the lower ore bands. */
    static final int OVERWORLD_MIN_HEIGHT = 64;
    /** Ancient debris reaches y 119, so the nether needs the next multiple of 16. */
    static final int NETHER_MIN_HEIGHT = 128;

    // Paper's own defaults, used when a key is missing from both files.
    static final boolean DEFAULT_ENABLED = false;
    static final int DEFAULT_ENGINE_MODE = 1;
    static final int DEFAULT_MAX_BLOCK_HEIGHT = 64;
    static final int DEFAULT_UPDATE_RADIUS = 2;
    static final boolean DEFAULT_USE_PERMISSION = false;

    private AntiXrayCheck() {
    }

    enum Dimension { OVERWORLD, NETHER, END }

    /**
     * Paper's effective anti-xray settings of one world.
     *
     * @param maxBlockHeight as written; Paper rounds it down to a multiple of 16
     * @param hiddenBlocks   block IDs without the {@code minecraft:} namespace, lower case
     */
    record Settings(boolean enabled, int engineMode, int maxBlockHeight, int updateRadius, boolean usePermission,
                    Set<String> hiddenBlocks, Set<String> replacementBlocks) {

        Settings {
            hiddenBlocks = Set.copyOf(hiddenBlocks);
            replacementBlocks = Set.copyOf(replacementBlocks);
        }

        /** The height Paper really uses: rounded down to a multiple of 16. */
        int effectiveMaxBlockHeight() {
            return Math.floorDiv(maxBlockHeight, 16) * 16;
        }
    }

    /** One loaded world and what could be read about it. */
    sealed interface World permits Read, Unreadable {
        String name();
    }

    record Read(String name, Dimension dimension, Settings settings) implements World {

        Read {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(settings, "settings");
        }
    }

    record Unreadable(String name, String reason) implements World {

        Unreadable {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(reason, "reason");
        }
    }

    static List<Finding> run(List<World> worlds, Set<String> exempt) {
        List<Finding> findings = new ArrayList<>();
        for (World world : worlds) {
            if (exempt.contains(world.name())) {
                findings.add(new Finding(Level.OK, TOPIC, world.name() + ": exempt (preflight.anti-xray-exempt-worlds)"
                        + (world instanceof Read read ? ", anti-xray " + (read.settings().enabled() ? "on" : "off") : "")));
                continue;
            }
            switch (world) {
                case Unreadable unreadable -> findings.add(new Finding(Level.WARN, TOPIC, unreadable.name()
                        + ": could not read Paper's anti-xray settings (" + unreadable.reason() + "); check them by hand"));
                case Read read -> findings.addAll(judge(read));
            }
        }
        return findings;
    }

    private static List<Finding> judge(Read world) {
        String name = world.name();
        Settings settings = world.settings();
        if (world.dimension() == Dimension.END) {
            return List.of(new Finding(Level.OK, TOPIC, name + ": the End has no ores to hide (anti-xray "
                    + (settings.enabled() ? "on" : "off") + ")"));
        }
        boolean nether = world.dimension() == Dimension.NETHER;
        if (!settings.enabled()) {
            return List.of(new Finding(Level.WARN, TOPIC, name + ": anti-xray is off, so X-ray clients see "
                    + (nether ? "ancient debris" : "ores") + " (anticheat.anti-xray.enabled)"));
        }
        List<Finding> findings = new ArrayList<>();
        int mode = settings.engineMode();
        if (mode == 1) {
            findings.add(new Finding(Level.WARN, TOPIC, name + ": engine-mode 1 hides only ores enclosed by solid"
                    + " blocks; ores beside caves stay visible. Use engine-mode 2"));
        } else if (mode != 2 && mode != 3) {
            findings.add(new Finding(Level.WARN, TOPIC, name + ": engine-mode " + mode + " is not 1, 2 or 3"));
        }
        Set<String> missing = new LinkedHashSet<>();
        (nether ? NETHER_ORES : OVERWORLD_ORES).stream().sorted()
                .filter(ore -> !settings.hiddenBlocks().contains(ore))
                .forEach(missing::add);
        if (!missing.isEmpty()) {
            findings.add(new Finding(Level.WARN, TOPIC, name + ": hidden-blocks lacks " + String.join(", ", missing)));
        }
        int minimum = nether ? NETHER_MIN_HEIGHT : OVERWORLD_MIN_HEIGHT;
        int height = settings.effectiveMaxBlockHeight();
        if (height < minimum) {
            findings.add(new Finding(Level.WARN, TOPIC, name + ": max-block-height " + height + " leaves ores above it"
                    + " visible; use at least " + minimum));
        }
        if (settings.updateRadius() <= 0) {
            findings.add(new Finding(Level.WARN, TOPIC, name + ": update-radius 0 is for testing only; use 2"));
        }
        if (settings.usePermission()) {
            findings.add(new Finding(Level.WARN, TOPIC, name + ": use-permission is on, so operators and players with"
                    + " paper.antixray.bypass see real ores"));
        }
        if (findings.isEmpty()) {
            findings.add(new Finding(Level.OK, TOPIC, name + ": engine-mode " + mode + ", "
                    + settings.hiddenBlocks().size() + " hidden block types up to y " + height));
        }
        return findings;
    }

    /**
     * The effective settings: a key in the world's file wins over {@code paper-world-defaults.yml}, a
     * missing key or {@code default} falls back to it, and a key missing from both has Paper's default.
     *
     * @param defaults values of {@code paper-world-defaults.yml} by dotted path
     * @param world    values of the world's {@code paper-world.yml} by dotted path
     * @throws IllegalArgumentException when a value has the wrong type
     */
    static Settings resolve(Function<String, Object> defaults, Function<String, Object> world) {
        Function<String, Object> value = key -> {
            Object own = world.apply(PREFIX + key);
            return own == null || "default".equals(own) ? defaults.apply(PREFIX + key) : own;
        };
        return new Settings(
                bool(value, "enabled", DEFAULT_ENABLED),
                whole(value, "engine-mode", DEFAULT_ENGINE_MODE),
                whole(value, "max-block-height", DEFAULT_MAX_BLOCK_HEIGHT),
                whole(value, "update-radius", DEFAULT_UPDATE_RADIUS),
                bool(value, "use-permission", DEFAULT_USE_PERMISSION),
                blocks(value, "hidden-blocks"),
                blocks(value, "replacement-blocks"));
    }

    private static boolean bool(Function<String, Object> value, String key, boolean fallback) {
        Object found = value.apply(key);
        if (found == null) {
            return fallback;
        }
        if (!(found instanceof Boolean flag)) {
            throw new IllegalArgumentException(PREFIX + key + " must be true or false, got: " + found);
        }
        return flag;
    }

    private static int whole(Function<String, Object> value, String key, int fallback) {
        Object found = value.apply(key);
        if (found == null) {
            return fallback;
        }
        if (!(found instanceof Integer || found instanceof Long)) {
            throw new IllegalArgumentException(PREFIX + key + " must be a whole number, got: " + found);
        }
        long number = ((Number) found).longValue();
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(PREFIX + key + " is out of range: " + number);
        }
        return (int) number;
    }

    private static Set<String> blocks(Function<String, Object> value, String key) {
        Object found = value.apply(key);
        if (found == null) {
            return Set.of();
        }
        if (!(found instanceof List<?> list)) {
            throw new IllegalArgumentException(PREFIX + key + " must be a list of block IDs, got: " + found);
        }
        Set<String> ids = new LinkedHashSet<>();
        for (Object entry : list) {
            if (entry == null) {
                continue;
            }
            String id = entry.toString().trim().toLowerCase(Locale.ROOT);
            ids.add(id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id);
        }
        return ids;
    }

    /** {@code preflight.anti-xray-exempt-worlds}: world names; anything that is not a list of names is refused. */
    static Set<String> exemptWorlds(Object configured) {
        if (configured == null) {
            return Set.of();
        }
        if (!(configured instanceof List<?> list)) {
            throw new IllegalArgumentException("preflight.anti-xray-exempt-worlds must be a list of world names, got: "
                    + configured);
        }
        Set<String> names = new LinkedHashSet<>();
        for (Object entry : list) {
            if (!(entry instanceof String name) || name.isBlank()) {
                throw new IllegalArgumentException("preflight.anti-xray-exempt-worlds must list world names, got: "
                        + entry);
            }
            names.add(name.trim());
        }
        return Set.copyOf(names);
    }
}
