package com.ourserver.gamecore.market;

import com.ourserver.gamecore.economy.Money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * The server shop's fixed prices ({@code /shop}): basic building blocks the server always sells at the
 * same price, apart from the player market. Each price is {@code shop.price-multiplier} (default 5)
 * times the block's sell base price, and at least {@link #MIN_PRICE}. Because the server never pays
 * more than twice the base price for a block, buying here and selling back can never make money.
 */
public final class ShopPrices {

    public static final String ENABLED_KEY = "shop.enabled";
    public static final String MULTIPLIER_KEY = "shop.price-multiplier";
    /** The cheapest anything costs: 0.05 coins. */
    static final Money MIN_PRICE = Money.ofMinor(5);
    static final BigDecimal DEFAULT_MULTIPLIER = BigDecimal.valueOf(5);
    /** The server pays at most this many times a block's base price; the multiplier must stay above it. */
    static final BigDecimal MOST_THE_SERVER_PAYS = BigDecimal.valueOf(2);

    /** What the shop sells, in menu order. Material names. */
    static final List<String> STOCK = List.of(
            "STONE", "COBBLESTONE", "SMOOTH_STONE", "STONE_BRICKS", "DEEPSLATE", "COBBLED_DEEPSLATE", "ANDESITE",
            "DIORITE", "GRANITE", "TUFF", "DIRT", "GRASS_BLOCK", "SAND", "RED_SAND", "GRAVEL", "CLAY", "SANDSTONE",
            "BRICKS", "GLASS", "TERRACOTTA", "OAK_LOG", "SPRUCE_LOG", "BIRCH_LOG", "JUNGLE_LOG", "ACACIA_LOG",
            "DARK_OAK_LOG", "MANGROVE_LOG", "CHERRY_LOG", "OAK_PLANKS", "SPRUCE_PLANKS", "BIRCH_PLANKS", "WHITE_WOOL",
            "WHITE_CONCRETE", "GRAY_CONCRETE", "BLACK_CONCRETE", "QUARTZ_BLOCK", "NETHERRACK", "BLACKSTONE",
            "END_STONE", "OBSIDIAN", "GLOWSTONE", "TORCH", "LADDER", "OAK_SLAB", "STONE_SLAB");

    private final Map<String, Money> prices;

    private ShopPrices(Map<String, Money> prices) {
        this.prices = prices;
    }

    /** No shop. */
    public static final ShopPrices NONE = new ShopPrices(Map.of());

    public static ShopPrices from(Function<String, Object> config) {
        Objects.requireNonNull(config, "config");
        if (Boolean.FALSE.equals(config.apply(ENABLED_KEY))) {
            return NONE;
        }
        return of(BlockPrices.multiplier(config.apply(MULTIPLIER_KEY) == null ? DEFAULT_MULTIPLIER : config.apply(MULTIPLIER_KEY)));
    }

    public static ShopPrices of(BigDecimal multiplier) {
        if (multiplier.compareTo(MOST_THE_SERVER_PAYS) <= 0) {
            throw new IllegalArgumentException(MULTIPLIER_KEY + " must be above " + MOST_THE_SERVER_PAYS
                    + ", or players could buy here and sell back for a profit; got " + multiplier);
        }
        Map<String, Money> prices = new LinkedHashMap<>();
        for (String name : STOCK) {
            BigDecimal coins = BlockPrices.priceInCoins(name).orElseThrow().multiply(multiplier);
            long minor = coins.multiply(BlockPrices.MINOR_PER_COIN).setScale(0, RoundingMode.CEILING).longValueExact();
            prices.put(name, Money.ofMinor(Math.max(MIN_PRICE.minor(), minor)));
        }
        return new ShopPrices(Collections.unmodifiableMap(prices));
    }

    /** Material name to the price of one item, in menu order. */
    public Map<String, Money> prices() {
        return prices;
    }
}
