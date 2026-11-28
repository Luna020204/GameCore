package com.ourserver.gamecore.quarry;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;

import java.util.Random;

/**
 * The quarry world: solid stone from just above the bottom up to {@link #TOP}, bedrock beneath it and
 * open air above. No caves, ores, structures, plants or mobs.
 */
public final class QuarryGenerator extends ChunkGenerator {

    /** The highest stone layer; players arrive standing on it. */
    public static final int TOP = 63;

    @Override
    public void generateNoise(WorldInfo world, Random random, int chunkX, int chunkZ, ChunkData data) {
        int bottom = world.getMinHeight();
        data.setRegion(0, bottom, 0, 16, bottom + 1, 16, Material.BEDROCK);
        data.setRegion(0, bottom + 1, 0, 16, TOP + 1, 16, Material.STONE);
    }

    @Override
    public Location getFixedSpawnLocation(World world, Random random) {
        return new Location(world, 0.5, TOP + 1, 0.5);
    }

    @Override
    public boolean shouldGenerateNoise() {
        return false;
    }

    @Override
    public boolean shouldGenerateSurface() {
        return false;
    }

    @Override
    public boolean shouldGenerateCaves() {
        return false;
    }

    @Override
    public boolean shouldGenerateDecorations() {
        return false;
    }

    @Override
    public boolean shouldGenerateMobs() {
        return false;
    }

    @Override
    public boolean shouldGenerateStructures() {
        return false;
    }
}
