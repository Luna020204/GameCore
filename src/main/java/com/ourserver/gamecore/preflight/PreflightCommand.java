package com.ourserver.gamecore.preflight;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.admin.AutoSellSwitch;
import com.ourserver.gamecore.economy.MarketResource;
import com.ourserver.gamecore.economy.MarketSettings;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.GameRules;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.stream.Stream;
import java.util.TreeSet;

/**
 * {@code /gccheck}: whether this server is set up the way the beta needs (GDD 10.1). Also run once
 * when the server has started, so a wrong setting shows up in the log before players join.
 * Admins only; reads settings, world rules, the backup folder and Paper's anti-xray files (MS-109,
 * {@link AntiXrayCheck}), and changes nothing.
 */
public final class PreflightCommand {

    public static final String NAME = "gccheck";
    public static final String PERMISSION = "gamecore.admin";
    public static final String DESCRIPTION = "Checks that the server is set up for the beta";
    /** File name prefix of scheduled backups (DatabaseBackups). */
    static final String SCHEDULED_PREFIX = "gamecore-";

    private final Plugin plugin;
    private final MarketSettings market;
    private final AutoSellSwitch autoSell;
    private final Optional<Duration> backupInterval;
    private final Path backupFolder;
    private final boolean itemTestCommands;

    public PreflightCommand(Plugin plugin, MarketSettings market, AutoSellSwitch autoSell, Optional<Duration> backupInterval,
                            Path backupFolder, boolean itemTestCommands) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.market = Objects.requireNonNull(market, "market");
        this.autoSell = Objects.requireNonNull(autoSell, "autoSell");
        this.backupInterval = Objects.requireNonNull(backupInterval, "backupInterval");
        this.backupFolder = Objects.requireNonNull(backupFolder, "backupFolder");
        this.itemTestCommands = itemTestCommands;
    }

    /** {@code config.yml} key listing worlds that need no anti-xray (MS-109). */
    public static final String ANTI_XRAY_EXEMPT_KEY = "preflight.anti-xray-exempt-worlds";
    static final String PAPER_DEFAULTS_FILE = "paper-world-defaults.yml";
    static final String PAPER_WORLD_FILE = "paper-world.yml";

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> {
                    context.getSource().getSender().sendMessage(report(findings()));
                    return Command.SINGLE_SUCCESS;
                })
                .build();
    }

    /** Logs every warning once, on the first tick after startup when every world is loaded. */
    public void checkAfterStartup() {
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            List<PreflightCheck.Finding> findings = findings();
            for (PreflightCheck.Finding finding : findings) {
                if (finding.level() == PreflightCheck.Level.WARN) {
                    plugin.getLogger().warning("Beta check (" + finding.topic() + "): " + finding.detail());
                }
            }
            long warnings = PreflightCheck.warnings(findings);
            plugin.getLogger().info("Beta check: " + (findings.size() - warnings) + " ok, " + warnings
                    + " warning(s). /" + NAME + " shows them all.");
        });
    }

    // Main thread. The beta rules, then Paper's anti-xray settings of every world (MS-109).
    private List<PreflightCheck.Finding> findings() {
        List<PreflightCheck.Finding> findings = new ArrayList<>(PreflightCheck.run(inputs()));
        Set<String> exempt;
        try {
            exempt = AntiXrayCheck.exemptWorlds(plugin.getConfig().get(ANTI_XRAY_EXEMPT_KEY));
        } catch (IllegalArgumentException e) {
            findings.add(new PreflightCheck.Finding(PreflightCheck.Level.WARN, AntiXrayCheck.TOPIC,
                    e.getMessage() + "; no world is exempt"));
            exempt = Set.of();
        }
        findings.addAll(AntiXrayCheck.run(antiXray(), exempt));
        return findings;
    }

    // Reads Paper's small YAML files from the server folder; Paper itself never changes them while running.
    private List<AntiXrayCheck.World> antiXray() {
        List<World> worlds = plugin.getServer().getWorlds();
        if (worlds.isEmpty()) {
            return List.of();
        }
        Path root = plugin.getServer().getWorldContainer().toPath().toAbsolutePath().normalize();
        List<Path> defaults = distinct(root.resolve("config").resolve(PAPER_DEFAULTS_FILE),
                Path.of("config", PAPER_DEFAULTS_FILE).toAbsolutePath().normalize());
        // Paper 26 keeps every dimension under the main world's folder: world/dimensions/<namespace>/<key>/.
        Path level = root.resolve(worlds.getFirst().getName());
        List<AntiXrayCheck.World> read = new ArrayList<>();
        for (World world : worlds) {
            NamespacedKey key = world.getKey();
            List<Path> own = distinct(world.getWorldFolder().toPath().toAbsolutePath().normalize().resolve(PAPER_WORLD_FILE),
                    level.resolve("dimensions").resolve(key.getNamespace()).resolve(key.getKey()).resolve(PAPER_WORLD_FILE));
            // The quarry is solid stone with no ores, so like the End it has nothing to hide.
            AntiXrayCheck.Dimension dimension = world.getName().equals(com.ourserver.gamecore.quarry.QuarryModule.WORLD_NAME)
                    ? AntiXrayCheck.Dimension.END : dimension(world.getEnvironment());
            read.add(PaperAntiXrayConfig.read(world.getName(), dimension, defaults, own));
        }
        return read;
    }

    static AntiXrayCheck.Dimension dimension(World.Environment environment) {
        return switch (environment) {
            case NETHER -> AntiXrayCheck.Dimension.NETHER;
            case THE_END -> AntiXrayCheck.Dimension.END;
            default -> AntiXrayCheck.Dimension.OVERWORLD; // NORMAL, and CUSTOM worlds may have ores
        };
    }

    private static List<Path> distinct(Path... paths) {
        return java.util.Arrays.stream(paths).distinct().toList();
    }

    // Main thread: world rules may only be read there. The folder listing is small and local.
    private PreflightCheck.Inputs inputs() {
        Set<MarketResource> priced = new TreeSet<>();
        for (MarketResource resource : MarketResource.values()) {
            if (market.curve(resource).isPresent()) {
                priced.add(resource);
            }
        }
        List<PreflightCheck.WorldRules> worlds = new ArrayList<>();
        for (World world : plugin.getServer().getWorlds()) {
            worlds.add(new PreflightCheck.WorldRules(world.getName(),
                    Boolean.TRUE.equals(world.getGameRuleValue(GameRules.KEEP_INVENTORY)),
                    !Boolean.FALSE.equals(world.getGameRuleValue(GameRules.PVP))));
        }
        return new PreflightCheck.Inputs(priced, autoSell.stopped(), backupInterval,
                newestBackupAge(backupFolder, System.currentTimeMillis()), itemTestCommands, worlds);
    }

    /** The age of the newest scheduled copy, or empty when the folder has none or cannot be read. */
    Optional<Duration> newestBackupAge(Path folder, long now) {
        if (!Files.isDirectory(folder)) {
            return Optional.empty();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(file -> {
                        String name = file.getFileName().toString();
                        return name.startsWith(SCHEDULED_PREFIX) && name.endsWith(".db");
                    })
                    .map(file -> {
                        try {
                            return Files.getLastModifiedTime(file).toMillis();
                        } catch (IOException e) {
                            return Long.MIN_VALUE;
                        }
                    })
                    .filter(time -> time != Long.MIN_VALUE)
                    .max(Long::compare)
                    .map(newest -> Duration.ofMillis(Math.max(0, now - newest)));
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not list " + folder, e);
            return Optional.empty();
        }
    }

    static Component report(List<PreflightCheck.Finding> findings) {
        long warnings = PreflightCheck.warnings(findings);
        Component text = Component.text("Beta check: ", NamedTextColor.GOLD)
                .append(warnings == 0
                        ? Component.text("everything is set up", NamedTextColor.GREEN)
                        : Component.text(warnings + " warning(s)", NamedTextColor.RED));
        for (PreflightCheck.Finding finding : findings) {
            boolean ok = finding.level() == PreflightCheck.Level.OK;
            text = text.appendNewline()
                    .append(Component.text(ok ? "  ok   " : "  WARN ", ok ? NamedTextColor.GREEN : NamedTextColor.RED))
                    .append(Component.text(finding.topic() + ": ", NamedTextColor.GRAY))
                    .append(Component.text(finding.detail(), ok ? NamedTextColor.GRAY : NamedTextColor.WHITE));
        }
        return text;
    }
}
