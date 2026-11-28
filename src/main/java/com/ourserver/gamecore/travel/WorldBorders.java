package com.ourserver.gamecore.travel;

import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.WorldBorder;

import java.util.Objects;
import java.util.logging.Logger;

/**
 * Applies {@link BorderSettings} on startup and answers whether places lie inside a world's
 * border. Main thread only.
 */
public final class WorldBorders {

    private final Server server;
    private final BorderSettings settings;

    public WorldBorders(Server server, BorderSettings settings) {
        this.server = Objects.requireNonNull(server, "server");
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    /** Sets the overworld and nether borders, centred on the overworld spawn. */
    public void apply(Logger logger) {
        if (!settings.enabled()) {
            logger.info("World border left as it is (" + BorderSettings.SIZE_KEY + ": 0)");
            return;
        }
        World overworld = server.getWorlds().stream()
                .filter(world -> world.getEnvironment() == World.Environment.NORMAL).findFirst().orElse(null);
        if (overworld == null) {
            logger.warning("No overworld loaded; the world border was not set");
            return;
        }
        Location spawn = overworld.getSpawnLocation();
        double x = spawn.getBlockX() + 0.5;
        double z = spawn.getBlockZ() + 0.5;
        for (World world : server.getWorlds()) {
            if (world.getName().equals(com.ourserver.gamecore.quarry.QuarryModule.WORLD_NAME)) {
                continue; // the quarry keeps its own small border
            }
            switch (world.getEnvironment()) {
                case NORMAL -> set(world, x, z, settings.size(), logger);
                case NETHER -> set(world, x / 8, z / 8, settings.netherSize(), logger);
                default -> { }
            }
        }
    }

    private static void set(World world, double x, double z, int size, Logger logger) {
        WorldBorder border = world.getWorldBorder();
        border.setCenter(x, z);
        border.setSize(size);
        logger.info("World border of " + world.getName() + ": " + size + " × " + size + " around "
                + (int) Math.floor(x) + ", " + (int) Math.floor(z));
    }

    /** Whether the whole rectangle of blocks lies inside the border of {@code world}. */
    public static boolean inside(World world, int minX, int minZ, int maxX, int maxZ) {
        WorldBorder border = world.getWorldBorder();
        Location center = border.getCenter();
        return BorderSettings.inside(center.getX(), center.getZ(), border.getSize(), minX, minZ, maxX, maxZ);
    }
}
