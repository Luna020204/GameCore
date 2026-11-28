package com.ourserver.gamecore.compression;

import java.util.List;
import java.util.Objects;

/**
 * One condensed item: a resource at a tier, for example bone meal at Tier 1.
 *
 * <p>{@link #ENABLED} lists the variants that exist on this server. Only these become custom
 * items; every other combination stays data only. The first beta enables Condensed Bone Meal.
 */
public record CompressionVariant(CompressionResource resource, CompressionTier tier) {

    public static final List<CompressionVariant> ENABLED = List.of(
            new CompressionVariant(CompressionResource.BONE_MEAL, CompressionTier.TIER_1),
            new CompressionVariant(CompressionResource.IRON, CompressionTier.TIER_1),
            new CompressionVariant(CompressionResource.GOLD, CompressionTier.TIER_1),
            new CompressionVariant(CompressionResource.DIAMOND, CompressionTier.TIER_1));

    public CompressionVariant {
        Objects.requireNonNull(resource, "resource");
        Objects.requireNonNull(tier, "tier");
        if (!resource.supports(tier)) {
            throw new IllegalArgumentException(
                    resource + " only goes up to " + resource.maxTier() + ", not " + tier);
        }
    }

    /** True if players can make this variant: its tier is enabled and it is in {@link #ENABLED}. */
    public boolean isEnabled() {
        return tier.isEnabled() && ENABLED.contains(this);
    }
}
