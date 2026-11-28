package com.ourserver.gamecore.market;

import com.ourserver.gamecore.economy.Money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * The server shop's fixed prices ({@code /shop}), apart from the player market, in two shops:
 *
 * <ul>
 *   <li><b>Building</b>: basic building blocks, every wool and concrete colour. Each price is
 *       {@code shop.price-multiplier} (default 5) times the block's sell base price, at least
 *       {@link #MIN_PRICE}. The server never pays more than twice the base price, so buying here and
 *       selling back can never make money.</li>
 *   <li><b>Factory</b>: what farms and machines are built from (hoppers, pistons, observers,
 *       redstone), priced on their own and dearer. No factory item can be crafted into a block the
 *       server pays more for than the item cost; a test checks every such recipe.</li>
 * </ul>
 */
public final class ShopPrices {

    public static final String ENABLED_KEY = "shop.enabled";
    public static final String MULTIPLIER_KEY = "shop.price-multiplier";
    /** The cheapest anything costs: 0.05 coins. */
    static final Money MIN_PRICE = Money.ofMinor(5);
    static final BigDecimal DEFAULT_MULTIPLIER = BigDecimal.valueOf(5);
    /** The server pays at most this many times a block's base price; the multiplier must stay above it. */
    static final BigDecimal MOST_THE_SERVER_PAYS = BigDecimal.valueOf(2);

    /** The two shops. */
    public enum Category {
        BUILDING("Building shop", "BRICKS", "Stone, earth, wood, glass, wool and concrete"),
        FACTORY("Factory shop", "HOPPER", "Hoppers, pistons, observers, redstone and more");

        private final String title;
        private final String icon;
        private final String blurb;

        Category(String title, String icon, String blurb) {
            this.title = title;
            this.icon = icon;
            this.blurb = blurb;
        }

        public String title() {
            return title;
        }

        /** The Material name shown for this shop in the menu. */
        public String icon() {
            return icon;
        }

        public String blurb() {
            return blurb;
        }
    }

    static final List<String> COLOURS = List.of("WHITE", "LIGHT_GRAY", "GRAY", "BLACK", "BROWN", "RED", "ORANGE", "YELLOW",
            "LIME", "GREEN", "CYAN", "LIGHT_BLUE", "BLUE", "PURPLE", "MAGENTA", "PINK");

    /** The building shop's blocks, in menu order, before the wool and concrete colours. Material names. */
    static final List<String> BUILDING = List.of(
            "STONE", "COBBLESTONE", "SMOOTH_STONE", "STONE_BRICKS", "DEEPSLATE", "COBBLED_DEEPSLATE", "ANDESITE",
            "DIORITE", "GRANITE", "TUFF", "DIRT", "GRASS_BLOCK", "SAND", "RED_SAND", "GRAVEL", "CLAY", "SANDSTONE",
            "BRICKS", "GLASS", "TERRACOTTA", "OAK_LOG", "SPRUCE_LOG", "BIRCH_LOG", "JUNGLE_LOG", "ACACIA_LOG",
            "DARK_OAK_LOG", "MANGROVE_LOG", "CHERRY_LOG", "OAK_PLANKS", "SPRUCE_PLANKS", "BIRCH_PLANKS",
            "QUARTZ_BLOCK", "NETHERRACK", "BLACKSTONE", "END_STONE", "OBSIDIAN", "GLOWSTONE", "TORCH", "LADDER",
            "OAK_SLAB", "STONE_SLAB");

    /** The factory shop, in menu order, with each price in coins. */
    static final Map<String, String> FACTORY = factory();

    private static Map<String, String> factory() {
        Map<String, String> prices = new LinkedHashMap<>();
        prices.put("HOPPER", "15");
        prices.put("CHEST", "2");
        prices.put("TRAPPED_CHEST", "3");
        prices.put("BARREL", "2");
        prices.put("FURNACE", "1.5");
        prices.put("BLAST_FURNACE", "12");
        prices.put("SMOKER", "4");
        prices.put("CRAFTER", "15");
        prices.put("DISPENSER", "6");
        prices.put("DROPPER", "5");
        prices.put("PISTON", "8");
        prices.put("STICKY_PISTON", "12");
        prices.put("OBSERVER", "10");
        // A redstone block pays at most 2 x 5 = 10, so 9 dust must cost more than that.
        prices.put("REDSTONE", "1.5");
        prices.put("REDSTONE_TORCH", "1.5");
        prices.put("REDSTONE_BLOCK", "15");
        prices.put("REPEATER", "4");
        prices.put("COMPARATOR", "8");
        prices.put("LEVER", "0.5");
        prices.put("STONE_BUTTON", "0.3");
        prices.put("STONE_PRESSURE_PLATE", "0.5");
        prices.put("TARGET", "3");
        prices.put("DAYLIGHT_DETECTOR", "6");
        prices.put("RAIL", "1");
        prices.put("POWERED_RAIL", "6");
        prices.put("DETECTOR_RAIL", "4");
        prices.put("SLIME_BLOCK", "10");
        prices.put("HONEY_BLOCK", "10");
        prices.put("COMPOSTER", "1");
        prices.put("IRON_BARS", "1");
        prices.put("SCAFFOLDING", "0.5");
        return Collections.unmodifiableMap(prices);
    }

    private final Map<Category, Map<String, Money>> shops;

    private ShopPrices(Map<Category, Map<String, Money>> shops) {
        this.shops = shops;
    }

    /** No shop. */
    public static final ShopPrices NONE = new ShopPrices(Map.of());

    public static ShopPrices from(Function<String, Object> config) {
        Objects.requireNonNull(config, "config");
        if (Boolean.FALSE.equals(config.apply(ENABLED_KEY))) {
            return NONE;
        }
        Object multiplier = config.apply(MULTIPLIER_KEY);
        return of(BlockPrices.multiplier(multiplier == null ? DEFAULT_MULTIPLIER : multiplier));
    }

    public static ShopPrices of(BigDecimal multiplier) {
        if (multiplier.compareTo(MOST_THE_SERVER_PAYS) <= 0) {
            throw new IllegalArgumentException(MULTIPLIER_KEY + " must be above " + MOST_THE_SERVER_PAYS
                    + ", or players could buy here and sell back for a profit; got " + multiplier);
        }
        Map<String, Money> building = new LinkedHashMap<>();
        for (String name : buildingStock()) {
            BigDecimal coins = BlockPrices.priceInCoins(name).orElseThrow().multiply(multiplier);
            building.put(name, atLeastMinimum(coins));
        }
        Map<String, Money> factory = new LinkedHashMap<>();
        FACTORY.forEach((name, coins) -> factory.put(name, atLeastMinimum(new BigDecimal(coins))));
        Map<Category, Map<String, Money>> shops = new EnumMap<>(Category.class);
        shops.put(Category.BUILDING, Collections.unmodifiableMap(building));
        shops.put(Category.FACTORY, Collections.unmodifiableMap(factory));
        return new ShopPrices(Collections.unmodifiableMap(shops));
    }

    /** The building shop's stock: the blocks, then every wool colour, then every concrete colour. */
    static List<String> buildingStock() {
        List<String> stock = new ArrayList<>(BUILDING);
        COLOURS.forEach(colour -> stock.add(colour + "_WOOL"));
        COLOURS.forEach(colour -> stock.add(colour + "_CONCRETE"));
        return stock;
    }

    private static Money atLeastMinimum(BigDecimal coins) {
        long minor = coins.multiply(BlockPrices.MINOR_PER_COIN).setScale(0, RoundingMode.CEILING).longValueExact();
        return Money.ofMinor(Math.max(MIN_PRICE.minor(), minor));
    }

    /** Whether there is any shop at all. */
    public boolean isEmpty() {
        return shops.isEmpty();
    }

    /** One shop's Material names and prices of one item, in menu order. */
    public Map<String, Money> prices(Category category) {
        return shops.getOrDefault(category, Map.of());
    }

    /** The price of one item in any shop, or null if no shop sells it. */
    public Money price(String name) {
        for (Map<String, Money> shop : shops.values()) {
            Money price = shop.get(name);
            if (price != null) {
                return price;
            }
        }
        return null;
    }
}
