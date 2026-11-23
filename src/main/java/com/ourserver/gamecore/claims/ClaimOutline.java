package com.ourserver.gamecore.claims;

import net.kyori.adventure.text.Component;
import org.bukkit.Color;
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Draws the edge of a rectangle in particles for one player for a few seconds (GDD 6.1: choosing
 * and checking a claim). Only that player sees it. A new outline replaces the player's old one.
 * Runs on the main thread and stops early when the player leaves or changes world.
 */
final class ClaimOutline {

    /** Kinds of outline, each with its own colour. */
    enum Kind {
        SELECTION(Color.YELLOW), OWN_CLAIM(Color.LIME), OTHER_CLAIM(Color.RED);

        private final Particle.DustOptions dust;

        Kind(Color color) {
            this.dust = new Particle.DustOptions(color, 1.5f);
        }
    }

    static final int SHOW_TICKS = 200;
    static final int PERIOD_TICKS = 10;
    // Points per drawing at most, so a big claim never floods the client.
    static final int MAX_POINTS = 400;
    // Only edges near the player are drawn; the rest would be out of view anyway.
    static final int VIEW_RADIUS = 96;

    private final Plugin plugin;
    private final Map<UUID, BukkitTask> shown = new ConcurrentHashMap<>();

    ClaimOutline(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    void show(Player player, ClaimArea area, Kind kind) {
        UUID id = player.getUniqueId();
        UUID world = area.world();
        hide(id);
        int[] runs = {0};
        BukkitTask task = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            Player viewer = plugin.getServer().getPlayer(id);
            if (viewer == null || !viewer.getWorld().getUID().equals(world) || runs[0]++ * PERIOD_TICKS >= SHOW_TICKS) {
                hide(id);
                return;
            }
            draw(viewer, area, kind);
        }, 0L, PERIOD_TICKS);
        shown.put(id, task);
    }

    /** What a following outline draws on one run: the area, its colour, and an action bar line. */
    record Frame(ClaimArea area, Kind kind, Component actionBar) {
    }

    /**
     * Redraws an outline every {@link #PERIOD_TICKS} for up to {@code ticks}, from {@code frame},
     * which is asked again each time, so the outline can move with the player. A null frame stops it;
     * running out of time stops it and calls {@code timedOut}.
     */
    void follow(Player player, int ticks, Function<Player, Frame> frame, Runnable timedOut) {
        UUID id = player.getUniqueId();
        hide(id);
        int[] runs = {0};
        BukkitTask task = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            Player viewer = plugin.getServer().getPlayer(id);
            if (viewer == null) {
                hide(id);
                return;
            }
            if (runs[0]++ * PERIOD_TICKS >= ticks) {
                hide(id);
                timedOut.run();
                return;
            }
            Frame next = frame.apply(viewer);
            if (next == null) {
                hide(id);
                return;
            }
            draw(viewer, next.area(), next.kind());
            viewer.sendActionBar(next.actionBar());
        }, 0L, PERIOD_TICKS);
        shown.put(id, task);
    }

    void hide(UUID player) {
        BukkitTask task = shown.remove(player);
        if (task != null) {
            task.cancel();
        }
    }

    /** Draws the outline once, now. Also used by {@link ClaimBorders} for its always-on edges. */
    static void draw(Player viewer, ClaimArea area, Kind kind) {
        double y = viewer.getLocation().getY() + 1.0;
        for (double[] point : points(area, viewer.getLocation().getX(), viewer.getLocation().getZ())) {
            viewer.spawnParticle(Particle.DUST, point[0], y, point[1], 1, 0, 0, 0, 0, kind.dust);
        }
    }

    /**
     * Points along the rectangle's outer edge (block edges, so a claim of x 0..9 runs from 0.0 to 10.0),
     * within {@link #VIEW_RADIUS} of the viewer, spaced so there are at most {@link #MAX_POINTS}.
     */
    static List<double[]> points(ClaimArea area, double viewerX, double viewerZ) {
        double minX = area.minX();
        double minZ = area.minZ();
        double maxX = area.maxX() + 1.0;
        double maxZ = area.maxZ() + 1.0;
        double perimeter = 2 * ((maxX - minX) + (maxZ - minZ));
        double step = Math.max(1.0, Math.ceil(perimeter / MAX_POINTS));
        List<double[]> points = new ArrayList<>();
        for (double x = minX; x <= maxX; x += step) {
            add(points, x, minZ, viewerX, viewerZ);
            add(points, x, maxZ, viewerX, viewerZ);
        }
        for (double z = minZ + step; z < maxZ; z += step) {
            add(points, minX, z, viewerX, viewerZ);
            add(points, maxX, z, viewerX, viewerZ);
        }
        // The far corner is missed when the step does not divide the side.
        add(points, maxX, minZ, viewerX, viewerZ);
        add(points, maxX, maxZ, viewerX, viewerZ);
        return dedupe(points);
    }

    private static void add(List<double[]> points, double x, double z, double viewerX, double viewerZ) {
        if (Math.abs(x - viewerX) <= VIEW_RADIUS && Math.abs(z - viewerZ) <= VIEW_RADIUS) {
            points.add(new double[] {x, z});
        }
    }

    private static List<double[]> dedupe(List<double[]> points) {
        List<double[]> unique = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (double[] point : points) {
            if (seen.add(point[0] + "," + point[1])) {
                unique.add(point);
            }
        }
        return unique;
    }
}
