package com.ourserver.gamecore.command;

import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.compression.CompressionRegistry;
import com.ourserver.gamecore.compression.CompressionResource;
import com.ourserver.gamecore.compression.CompressionTier;
import com.ourserver.gamecore.compression.CompressionVariant;
import com.ourserver.gamecore.economy.MarketResource;
import com.ourserver.gamecore.market.BlockPrices;
import org.bukkit.Material;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Which items the server buys and how many raw items they are (GDD 3.3), with no ItemStack so it can
 * be tested without a server.
 *
 * <ul>
 *   <li>A vanilla raw item of a market resource (iron ingot, gold ingot, bone meal) is 1 raw item.
 *       Renamed vanilla items count; any GameCore custom item of the same material does not.</li>
 *   <li>A valid Tier 1 condensed item is {@link CompressionTier#rawAmount()} (576) raw items.
 *       Outdated or damaged condensed items, and higher tiers, are not bought (GDD: Tier 2 and 3
 *       are never sold to the server).</li>
 *   <li>Any other placeable block the server buys ({@link BlockPrices}) is that block's own resource,
 *       or a core resource in block form: an iron block is 9 iron.</li>
 * </ul>
 */
public final class SellableItems {

    private final CompressionRegistry compression;
    private final BlockPrices blocks;
    private final java.util.function.Function<CustomItemIdentification, Optional<MarketResource>> extra;
    private final Map<Material, MarketResource> rawMaterials = new EnumMap<>(Material.class);

    public SellableItems(CompressionRegistry compression) {
        this(compression, BlockPrices.NONE);
    }

    /** {@code blocks} adds every placeable block the server buys, each at its own price. */
    public SellableItems(CompressionRegistry compression, BlockPrices blocks) {
        this(compression, blocks, identification -> Optional.empty());
    }

    /** {@code extra} names the market resource of other custom items the server buys (quarry gems). */
    public SellableItems(CompressionRegistry compression, BlockPrices blocks,
                         java.util.function.Function<CustomItemIdentification, Optional<MarketResource>> extra) {
        this.compression = Objects.requireNonNull(compression, "compression");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
        this.extra = Objects.requireNonNull(extra, "extra");
        for (MarketResource resource : MarketResource.values()) {
            rawMaterials.put(compressionResource(resource).rawMaterial(), resource);
        }
    }

    /** One stack's resource and raw quantity, or empty if the server does not buy it. */
    public Optional<Sellable> classify(Material material, int amount, CustomItemIdentification identification) {
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(identification, "identification");
        if (amount < 1) {
            return Optional.empty();
        }
        if (identification instanceof CustomItemIdentification.NotCustom) {
            MarketResource resource = rawMaterials.get(material);
            if (resource != null) {
                return Optional.of(new Sellable(resource, amount));
            }
            return blocks.sale(material).map(sale -> new Sellable(sale.resource(),
                    Math.multiplyExact((long) amount, sale.rawPerItem()), true));
        }
        if (!(identification instanceof CustomItemIdentification.Valid)) {
            return Optional.empty();
        }
        Optional<MarketResource> other = extra.apply(identification);
        if (other.isPresent()) {
            return Optional.of(new Sellable(other.get(), amount));
        }
        Optional<CompressionVariant> variant = compression.variantOf(identification);
        if (variant.isEmpty() || variant.get().tier() != CompressionTier.TIER_1) {
            return Optional.empty();
        }
        return marketResource(variant.get().resource())
                .map(resource -> new Sellable(resource, Math.multiplyExact((long) amount, CompressionTier.TIER_1.rawAmount())));
    }

    /** The compression resource with the same name; every market resource has one. */
    static CompressionResource compressionResource(MarketResource resource) {
        return CompressionResource.valueOf(resource.name());
    }

    private static Optional<MarketResource> marketResource(CompressionResource resource) {
        return MarketResource.fromCode(resource.idName());
    }

    /**
     * A sellable stack: its resource, how many raw items it is, and whether it is a block, which
     * {@code /sell inventory} leaves alone so building blocks are never sold by accident.
     */
    public record Sellable(MarketResource resource, long rawQuantity, boolean block) {

        public Sellable(MarketResource resource, long rawQuantity) {
            this(resource, rawQuantity, false);
        }

        public Sellable {
            Objects.requireNonNull(resource, "resource");
            if (rawQuantity < 1) {
                throw new IllegalArgumentException("rawQuantity must be at least 1, got " + rawQuantity);
            }
        }
    }
}
