package com.ourserver.gamecore.compression;

import org.bukkit.Material;
import java.util.Locale;

/**
 * The resources that can be condensed, the raw item each one is made from, and the highest
 * tier it reaches. All eleven are defined so the data model is complete; which ones players
 * can actually make is decided by {@link CompressionVariant#ENABLED}.
 */
public enum CompressionResource {

    IRON(Material.IRON_INGOT, CompressionTier.TIER_3),
    GOLD(Material.GOLD_INGOT, CompressionTier.TIER_3),
    EMERALD(Material.EMERALD, CompressionTier.TIER_3),
    SLIME_BALL(Material.SLIME_BALL, CompressionTier.TIER_2),
    REDSTONE(Material.REDSTONE, CompressionTier.TIER_2),
    COPPER(Material.COPPER_INGOT, CompressionTier.TIER_2),
    BONE_MEAL(Material.BONE_MEAL, CompressionTier.TIER_1),
    KELP(Material.KELP, CompressionTier.TIER_1),
    BAMBOO(Material.BAMBOO, CompressionTier.TIER_1),
    CACTUS(Material.CACTUS, CompressionTier.TIER_1),
    COBBLESTONE(Material.COBBLESTONE, CompressionTier.TIER_1),
    // Condensed for gear only (condensed armor and tools); the server does not buy diamonds.
    DIAMOND(Material.DIAMOND, CompressionTier.TIER_1);

    private final Material rawMaterial;
    private final CompressionTier maxTier;

    CompressionResource(Material rawMaterial, CompressionTier maxTier) {
        this.rawMaterial = rawMaterial;
        this.maxTier = maxTier;
    }

    /** The vanilla item this resource is condensed from. */
    public Material rawMaterial() {
        return rawMaterial;
    }

    public CompressionTier maxTier() {
        return maxTier;
    }

    public boolean supports(CompressionTier tier) {
        return tier.level() <= maxTier.level();
    }

    /**
     * The resource's part of a condensed item ID, for example {@code bone_meal} in
     * {@code condensed_bone_meal}. Released IDs never change, so neither may this.
     */
    public String idName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
