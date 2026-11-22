package com.ourserver.gamecore.preflight;

import com.ourserver.gamecore.economy.MarketResource;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Checks that a server is set up the way the beta needs (GDD 10.1 Go conditions, 2.2 PvP and death
 * rules, 3.1 server buying, 6.2 operator tools). Pure Java: {@link PreflightCommand} gathers the
 * inputs from Paper and the config.
 */
final class PreflightCheck {

    private PreflightCheck() {
    }

    /**
     * What the check looks at.
     *
     * @param pricedResources resources with a price curve in {@code market.resources}
     * @param autoSellStopped whether an admin stopped Auto-Sell Terminals
     * @param backupInterval  scheduled backup interval, empty when scheduled backups are off
     * @param newestBackupAge age of the newest scheduled copy, empty when there is none yet
     * @param itemTestCommands whether the development-only item test commands are on
     * @param worlds          the loaded worlds' rules
     */
    record Inputs(Set<MarketResource> pricedResources, boolean autoSellStopped, Optional<Duration> backupInterval,
                  Optional<Duration> newestBackupAge, boolean itemTestCommands, List<WorldRules> worlds) {

        Inputs {
            pricedResources = Set.copyOf(pricedResources);
            Objects.requireNonNull(backupInterval, "backupInterval");
            Objects.requireNonNull(newestBackupAge, "newestBackupAge");
            worlds = List.copyOf(worlds);
        }
    }

    record WorldRules(String name, boolean keepInventory, boolean pvp) {

        WorldRules {
            Objects.requireNonNull(name, "name");
        }
    }

    enum Level { OK, WARN }

    record Finding(Level level, String topic, String detail) {

        Finding {
            Objects.requireNonNull(level, "level");
            Objects.requireNonNull(topic, "topic");
            Objects.requireNonNull(detail, "detail");
        }
    }

    static List<Finding> run(Inputs inputs) {
        List<Finding> findings = new ArrayList<>();
        for (MarketResource resource : MarketResource.values()) {
            findings.add(inputs.pricedResources().contains(resource)
                    ? new Finding(Level.OK, "market", resource.code() + " has a price curve")
                    : new Finding(Level.WARN, "market", resource.code() + " has no price curve, so /sell and terminals"
                    + " will not buy it (market.resources)"));
        }
        findings.add(inputs.autoSellStopped()
                ? new Finding(Level.WARN, "auto-sell", "Auto-Sell Terminals are stopped (/gcadmin autosell resume)")
                : new Finding(Level.OK, "auto-sell", "Auto-Sell Terminals may sell"));
        findings.add(backups(inputs.backupInterval(), inputs.newestBackupAge()));
        findings.add(inputs.itemTestCommands()
                ? new Finding(Level.WARN, "debug", "item test commands are on (debug.item-test-commands);"
                + " turn them off for players")
                : new Finding(Level.OK, "debug", "item test commands are off"));
        if (inputs.worlds().isEmpty()) {
            findings.add(new Finding(Level.WARN, "worlds", "no world is loaded"));
        }
        for (WorldRules world : inputs.worlds()) {
            findings.add(world.keepInventory()
                    ? new Finding(Level.WARN, "rules", world.name() + ": keepInventory is on, but players must drop"
                    + " everything on death (GDD 2.2)")
                    : new Finding(Level.OK, "rules", world.name() + ": items drop on death"));
            findings.add(world.pvp()
                    ? new Finding(Level.OK, "rules", world.name() + ": PvP is on")
                    : new Finding(Level.WARN, "rules", world.name() + ": PvP is off, but the beta allows PvP"
                    + " everywhere (GDD 2.2)"));
        }
        return findings;
    }

    // A copy older than two intervals means scheduled backups are not happening.
    private static Finding backups(Optional<Duration> interval, Optional<Duration> newest) {
        if (interval.isEmpty()) {
            return new Finding(Level.WARN, "backups", "scheduled backups are off (database.backup.interval-minutes: 0)");
        }
        long minutes = interval.get().toMinutes();
        if (newest.isEmpty()) {
            return new Finding(Level.OK, "backups", "every " + minutes + " min; no copy yet");
        }
        long age = newest.get().toMinutes();
        return newest.get().compareTo(interval.get().multipliedBy(2)) > 0
                ? new Finding(Level.WARN, "backups", "the newest copy is " + age + " min old, but one is due every "
                + minutes + " min")
                : new Finding(Level.OK, "backups", "every " + minutes + " min; newest copy " + age + " min old");
    }

    static long warnings(List<Finding> findings) {
        return findings.stream().filter(finding -> finding.level() == Level.WARN).count();
    }
}
