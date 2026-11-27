package com.ourserver.gamecore.market;

import com.ourserver.gamecore.economy.MarketResource;
import com.ourserver.gamecore.economy.PriceCurve;
import org.bukkit.Material;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * What the server pays for every placeable block, by rarity: the more common, the cheaper.
 *
 * <p>Each block is its own market resource with its own 24-hour supply, so its price falls as it is
 * sold and recovers as those sales age, like iron (GDD 3.1). A few blocks are a core resource in
 * block form and sell as that resource: an iron block is 9 iron, an iron ore 1 iron. Blocks no
 * survival player can get (bedrock, command blocks, spawners) and shulker boxes, which hold items,
 * are not bought.
 *
 * <p>A block's base price B is the price at V = T. The curve around it: T = 2000 / price in coins
 * (between 20 and 20,000), so cheap blocks take many sales to fall; floor L = B / 10; ceiling
 * H = 2B, the price with no sales. {@code market.blocks.price-multiplier} scales every block price.
 */
public final class BlockPrices {

    public static final String ENABLED_KEY = "market.blocks.enabled";
    public static final String MULTIPLIER_KEY = "market.blocks.price-multiplier";

    /** How one block item sells: as {@code rawPerItem} raw items of {@code resource}. */
    public record Sale(MarketResource resource, long rawPerItem) {
        public Sale {
            Objects.requireNonNull(resource, "resource");
            if (rawPerItem < 1) {
                throw new IllegalArgumentException("rawPerItem must be at least 1, got " + rawPerItem);
            }
        }
    }

    /** Blocks a survival player cannot get, or that would be lost with what they hold. */
    static final Set<String> NOT_BOUGHT = Set.of("BEDROCK", "BARRIER", "LIGHT", "STRUCTURE_VOID", "JIGSAW", "SPAWNER",
            "TRIAL_SPAWNER", "VAULT", "END_PORTAL_FRAME", "REINFORCED_DEEPSLATE", "BUDDING_AMETHYST",
            "PETRIFIED_OAK_SLAB", "DRAGON_EGG", "FROGSPAWN", "CHORUS_PLANT", "FARMLAND", "DIRT_PATH",
            "SUSPICIOUS_SAND", "SUSPICIOUS_GRAVEL", "PLAYER_HEAD", "KNOWLEDGE_BOOK", "DEBUG_STICK");

    /** Core resources in block form. */
    static final Map<String, Sale> CORE_BLOCKS = Map.of(
            "IRON_BLOCK", new Sale(MarketResource.IRON, 9), "RAW_IRON_BLOCK", new Sale(MarketResource.IRON, 9),
            "IRON_ORE", new Sale(MarketResource.IRON, 1), "DEEPSLATE_IRON_ORE", new Sale(MarketResource.IRON, 1),
            "GOLD_BLOCK", new Sale(MarketResource.GOLD, 9), "RAW_GOLD_BLOCK", new Sale(MarketResource.GOLD, 9),
            "GOLD_ORE", new Sale(MarketResource.GOLD, 1), "DEEPSLATE_GOLD_ORE", new Sale(MarketResource.GOLD, 1),
            "BONE_BLOCK", new Sale(MarketResource.BONE_MEAL, 9));

    /** The commonest terrain: what every pickaxe and shovel digs up by the stack. 0.01 coins. */
    static final Set<String> FILLER = Set.of("STONE", "COBBLESTONE", "DIRT", "COARSE_DIRT", "ROOTED_DIRT", "GRASS_BLOCK",
            "PODZOL", "MYCELIUM", "SAND", "RED_SAND", "GRAVEL", "NETHERRACK", "DEEPSLATE", "COBBLED_DEEPSLATE",
            "ANDESITE", "DIORITE", "GRANITE", "TUFF", "CALCITE", "BLACKSTONE", "BASALT", "SMOOTH_BASALT", "END_STONE",
            "SOUL_SAND", "SOUL_SOIL", "SNOW_BLOCK", "CLAY", "MUD", "PACKED_MUD", "DRIPSTONE_BLOCK", "SANDSTONE",
            "RED_SANDSTONE", "TERRACOTTA", "ICE", "MAGMA_BLOCK");

    /** Ores and other blocks priced on their own, in coins. Rarer is dearer. */
    static final Map<String, String> PRICED = Map.ofEntries(
            Map.entry("COAL_ORE", "0.3"), Map.entry("DEEPSLATE_COAL_ORE", "0.3"),
            Map.entry("COPPER_ORE", "0.3"), Map.entry("DEEPSLATE_COPPER_ORE", "0.3"),
            Map.entry("NETHER_QUARTZ_ORE", "0.3"), Map.entry("NETHER_GOLD_ORE", "0.3"),
            Map.entry("REDSTONE_ORE", "0.8"), Map.entry("DEEPSLATE_REDSTONE_ORE", "0.8"),
            Map.entry("LAPIS_ORE", "1"), Map.entry("DEEPSLATE_LAPIS_ORE", "1"),
            Map.entry("DIAMOND_ORE", "15"), Map.entry("DEEPSLATE_DIAMOND_ORE", "15"),
            Map.entry("EMERALD_ORE", "15"), Map.entry("DEEPSLATE_EMERALD_ORE", "15"),
            Map.entry("ANCIENT_DEBRIS", "40"),
            Map.entry("COAL_BLOCK", "2.5"), Map.entry("RAW_COPPER_BLOCK", "2"), Map.entry("REDSTONE_BLOCK", "5"),
            Map.entry("LAPIS_BLOCK", "6"), Map.entry("QUARTZ_BLOCK", "1"), Map.entry("AMETHYST_BLOCK", "1"),
            Map.entry("DIAMOND_BLOCK", "120"), Map.entry("EMERALD_BLOCK", "120"), Map.entry("NETHERITE_BLOCK", "2000"),
            Map.entry("OBSIDIAN", "0.5"), Map.entry("CRYING_OBSIDIAN", "1"), Map.entry("GLOWSTONE", "0.4"),
            Map.entry("SEA_LANTERN", "1"), Map.entry("SPONGE", "8"), Map.entry("WET_SPONGE", "8"),
            Map.entry("SLIME_BLOCK", "2"), Map.entry("HONEY_BLOCK", "2"), Map.entry("HONEYCOMB_BLOCK", "1.5"),
            Map.entry("BLUE_ICE", "0.2"), Map.entry("PACKED_ICE", "0.05"),
            Map.entry("BEACON", "400"), Map.entry("CONDUIT", "300"), Map.entry("HEAVY_CORE", "200"),
            Map.entry("DRAGON_HEAD", "300"), Map.entry("ENCHANTING_TABLE", "40"), Map.entry("ANVIL", "25"),
            Map.entry("CHIPPED_ANVIL", "15"), Map.entry("DAMAGED_ANVIL", "8"), Map.entry("ENDER_CHEST", "15"),
            Map.entry("LODESTONE", "30"), Map.entry("RESPAWN_ANCHOR", "20"), Map.entry("JUKEBOX", "15"),
            Map.entry("SCULK_CATALYST", "10"), Map.entry("SCULK_SHRIEKER", "10"), Map.entry("TNT", "1"),
            // Bone meal spreads moss for free, so moss must not pay more than the bone meal it took.
            Map.entry("MOSS_BLOCK", "0.003"), Map.entry("MOSS_CARPET", "0.002"),
            Map.entry("PALE_MOSS_BLOCK", "0.003"), Map.entry("PALE_MOSS_CARPET", "0.002"));

    /** Shapes made from a base block, and what each is worth next to it (a slab is half a block). */
    static final List<Map.Entry<String, BigDecimal>> SHAPES = List.of(
            Map.entry("_PRESSURE_PLATE", BigDecimal.ONE), Map.entry("_HANGING_SIGN", BigDecimal.ONE),
            Map.entry("_FENCE_GATE", BigDecimal.ONE), Map.entry("_SLAB", new BigDecimal("0.5")),
            Map.entry("_STAIRS", BigDecimal.ONE), Map.entry("_WALL", BigDecimal.ONE), Map.entry("_FENCE", BigDecimal.ONE),
            Map.entry("_BUTTON", new BigDecimal("0.5")), Map.entry("_TRAPDOOR", BigDecimal.ONE),
            Map.entry("_DOOR", BigDecimal.ONE), Map.entry("_SIGN", BigDecimal.ONE));

    /** The longest resource code market_sales accepts; a few long-named decorative blocks are left out. */
    static final int MAX_CODE_LENGTH = 32;

    static final BigDecimal FILLER_PRICE = new BigDecimal("0.01");
    /** Everything not priced otherwise: plants, crafted blocks and decorations. */
    static final BigDecimal DEFAULT_PRICE = new BigDecimal("0.01");
    static final BigDecimal MINOR_PER_COIN = BigDecimal.valueOf(100);

    private final Map<Material, Sale> sales;
    private final Map<MarketResource, PriceCurve> curves;

    private BlockPrices(Map<Material, Sale> sales, Map<MarketResource, PriceCurve> curves) {
        this.sales = sales;
        this.curves = curves;
    }

    /** Nothing is bought as a block. */
    public static final BlockPrices NONE = new BlockPrices(Map.of(), Map.of());

    /**
     * Prices for every placeable block, from {@code market.blocks} in config; NONE when switched off.
     * Needs a running server, which knows which items are blocks.
     */
    public static BlockPrices from(Function<String, Object> config) {
        return from(config, BlockPrices::placeableBlockNames);
    }

    static BlockPrices from(Function<String, Object> config, Supplier<Collection<String>> placeable) {
        Objects.requireNonNull(config, "config");
        Object enabled = config.apply(ENABLED_KEY);
        if (Boolean.FALSE.equals(enabled)) {
            return NONE;
        }
        return of(multiplier(config.apply(MULTIPLIER_KEY)), placeable.get());
    }

    // Material.isBlock and isItem read the server's registries, so this runs only on a server.
    static List<String> placeableBlockNames() {
        return Arrays.stream(Material.values())
                .filter(material -> !material.isLegacy() && material.isItem() && material.isBlock() && !material.isAir())
                .map(Material::name).toList();
    }

    /**
     * Prices for the {@code placeable} blocks (Material names of items that place a block), each price
     * times {@code multiplier}.
     */
    public static BlockPrices of(BigDecimal multiplier, Collection<String> placeable) {
        if (multiplier.signum() <= 0) {
            throw new IllegalArgumentException(MULTIPLIER_KEY + " must be above 0, got " + multiplier);
        }
        Map<Material, Sale> sales = new EnumMap<>(Material.class);
        Map<MarketResource, PriceCurve> curves = new TreeMap<>();
        for (String name : placeable) {
            Material material = Material.getMaterial(name);
            if (material == null || !sellable(name)) {
                continue;
            }
            Sale core = CORE_BLOCKS.get(name);
            if (core != null) {
                sales.put(material, core);
                continue;
            }
            Optional<BigDecimal> coins = priceInCoins(name);
            if (coins.isEmpty()) {
                continue;
            }
            MarketResource resource = MarketResource.block(name.toLowerCase(Locale.ROOT));
            sales.put(material, new Sale(resource, 1));
            curves.put(resource, curve(coins.get().multiply(multiplier)));
        }
        return new BlockPrices(Collections.unmodifiableMap(sales), Collections.unmodifiableMap(curves));
    }

    /** How this item sells as a block, or empty if the server does not buy it as one. */
    public Optional<Sale> sale(Material material) {
        return Optional.ofNullable(sales.get(Objects.requireNonNull(material, "material")));
    }

    /** The price curve of every block resource, for {@code MarketSettings.with}. */
    public Map<MarketResource, PriceCurve> curves() {
        return curves;
    }

    /** How many block items the server buys. */
    public int size() {
        return sales.size();
    }

    // A placeable block, minus the ones the server never buys.
    static boolean sellable(String name) {
        // market_sales stores a resource code of 1-32 lowercase letters and underscores (V3).
        return name.length() <= MAX_CODE_LENGTH && name.matches("[A-Z_]+") && !name.startsWith("LEGACY_") && !NOT_BOUGHT.contains(name) && !name.endsWith("SHULKER_BOX") && !name.startsWith("INFESTED_")
                && !name.contains("COMMAND_BLOCK") && !name.startsWith("STRUCTURE_") && !name.startsWith("TEST_");
    }

    /** A block's base price in coins, before the multiplier. */
    static Optional<BigDecimal> priceInCoins(String name) {
        String fixed = PRICED.get(name);
        if (fixed != null) {
            return Optional.of(new BigDecimal(fixed));
        }
        if (FILLER.contains(name)) {
            return Optional.of(FILLER_PRICE);
        }
        if (name.contains("COPPER")) {
            return Optional.of(copperPrice(name));
        }
        for (Map.Entry<String, BigDecimal> shape : SHAPES) {
            if (name.endsWith(shape.getKey())) {
                String base = name.substring(0, name.length() - shape.getKey().length());
                return Optional.of(familyPrice(base).multiply(shape.getValue()));
            }
        }
        return Optional.of(ownPrice(name));
    }

    // A shaped block is worth what its base block is: OAK_SLAB is half of OAK_PLANKS, BRICK_STAIRS of BRICKS.
    static BigDecimal familyPrice(String base) {
        for (String candidate : List.of(base + "_PLANKS", base, base + "S", base + "_BLOCK")) {
            if (Material.getMaterial(candidate) != null && !candidate.equals(base + "_SLAB")) {
                return ownPrice(candidate);
            }
        }
        return DEFAULT_PRICE;
    }

    // The price of a block that is not a shape of another.
    static BigDecimal ownPrice(String name) {
        String fixed = PRICED.get(name);
        if (fixed != null) {
            return new BigDecimal(fixed);
        }
        if (FILLER.contains(name)) {
            return FILLER_PRICE;
        }
        if (name.contains("COPPER")) {
            return copperPrice(name);
        }
        if (name.endsWith("_LOG") || name.endsWith("_WOOD") || name.endsWith("_STEM") || name.endsWith("_HYPHAE")
                || name.equals("BAMBOO_BLOCK") || name.equals("STRIPPED_BAMBOO_BLOCK")) {
            return new BigDecimal("0.04");
        }
        if (name.endsWith("_PLANKS") || name.endsWith("_LEAVES") || name.endsWith("_GLASS_PANE") || name.equals("GLASS_PANE")) {
            return FILLER_PRICE;
        }
        if (name.endsWith("_WOOL")) {
            return new BigDecimal("0.04");
        }
        // Dye turns 8 cheap blocks into 8 coloured ones; the coloured ones pay only a little more.
        if (name.endsWith("_CONCRETE") || name.endsWith("_GLAZED_TERRACOTTA")) {
            return new BigDecimal("0.015");
        }
        if (name.endsWith("_CONCRETE_POWDER") || name.endsWith("_TERRACOTTA")) {
            return new BigDecimal("0.012");
        }
        if (name.endsWith("_CARPET") || name.endsWith("_SAPLING") || name.endsWith("_PROPAGULE") || name.equals("GLASS")) {
            return new BigDecimal("0.02");
        }
        if (name.endsWith("_HEAD") || name.endsWith("_SKULL")) {
            return new BigDecimal("25");
        }
        return DEFAULT_PRICE;
    }

    // Copper blocks are 9 ingots; cut copper and its slabs and stairs keep that value, but doors,
    // grates and bulbs take fewer ingots per item, so they pay little.
    static BigDecimal copperPrice(String name) {
        if (name.endsWith("COPPER") || name.endsWith("COPPER_BLOCK") || name.endsWith("COPPER_STAIRS")) {
            return new BigDecimal("2");
        }
        if (name.endsWith("COPPER_SLAB")) {
            return BigDecimal.ONE;
        }
        return new BigDecimal("0.2");
    }

    // B in minor units; T = 2000 / coins, 20 to 20,000; L = B / 10; H = 2B.
    static PriceCurve curve(BigDecimal coins) {
        BigDecimal base = coins.multiply(MINOR_PER_COIN).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros();
        long threshold = BigDecimal.valueOf(2000).divide(coins, 0, RoundingMode.HALF_UP).longValue();
        threshold = Math.max(20, Math.min(20_000, threshold));
        BigDecimal floor = base.divide(BigDecimal.TEN, 6, RoundingMode.HALF_UP).stripTrailingZeros();
        BigDecimal ceiling = base.multiply(BigDecimal.TWO).stripTrailingZeros();
        return new PriceCurve(base, threshold, floor, ceiling);
    }

    static BigDecimal multiplier(Object value) {
        if (value == null) {
            return BigDecimal.ONE;
        }
        if (!(value instanceof Number) && !(value instanceof String)) {
            throw new IllegalArgumentException(MULTIPLIER_KEY + " must be a number, got: \"" + value + "\"");
        }
        try {
            return new BigDecimal(value.toString().trim().toLowerCase(Locale.ROOT));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(MULTIPLIER_KEY + " must be a number, got: \"" + value + "\"");
        }
    }
}
