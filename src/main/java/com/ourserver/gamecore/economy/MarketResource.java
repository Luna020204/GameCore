package com.ourserver.gamecore.economy;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;

/**
 * A resource the server buys. Each has its own price and its own 24-hour supply, counted in raw
 * items (one Tier 1 condensed item counts as 576).
 *
 * <p>The three core resources (GDD 3.3: iron, gold and bone meal) are priced in {@code config.yml}
 * and listed by {@link #values()}. Every placeable block is also a resource of its own, made with
 * {@link #block(String)} and priced by its rarity; blocks are not in {@link #values()}.
 *
 * <p>{@link #code()} is stored in the database and must never change. A core code matches the
 * compression resource's ID name, so a condensed item and its raw item settle as the same resource;
 * a block's code is its Minecraft item key, such as {@code oak_log}.
 */
public final class MarketResource implements Comparable<MarketResource> {

    public static final MarketResource IRON = new MarketResource("iron", 0);
    public static final MarketResource GOLD = new MarketResource("gold", 1);
    public static final MarketResource BONE_MEAL = new MarketResource("bone_meal", 2);

    private static final MarketResource[] CORE = {IRON, GOLD, BONE_MEAL};
    private static final int BLOCK = Integer.MAX_VALUE;
    private static final Pattern CODE = Pattern.compile("[a-z_]{1,32}");
    private static final ConcurrentMap<String, MarketResource> BLOCKS = new ConcurrentHashMap<>();

    private final String code;
    private final int order;

    private MarketResource(String code, int order) {
        this.code = code;
        this.order = order;
    }

    /** The core resources, in their fixed order. Blocks are not listed here. */
    public static MarketResource[] values() {
        return CORE.clone();
    }

    /** The block resource with this item key, made once and shared. */
    public static MarketResource block(String code) {
        Objects.requireNonNull(code, "code");
        if (!CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("A block code is 1-32 lowercase letters and underscores: " + code);
        }
        for (MarketResource core : CORE) {
            if (core.code.equals(code)) {
                throw new IllegalArgumentException(code + " is a core resource, not a block");
            }
        }
        return BLOCKS.computeIfAbsent(code, key -> new MarketResource(key, BLOCK));
    }

    /** The stored code: 1-32 lowercase letters and underscores, as market_sales requires. */
    public String code() {
        return code;
    }

    /** The code in upper case, as the enum name was before blocks became resources. */
    public String name() {
        return code.toUpperCase(Locale.ROOT);
    }

    /** Whether this is a block resource rather than one of the core three. */
    public boolean isBlock() {
        return order == BLOCK;
    }

    /** The core resource or already-made block resource with this stored code, if any. */
    public static Optional<MarketResource> fromCode(String code) {
        Objects.requireNonNull(code, "code");
        for (MarketResource core : CORE) {
            if (core.code.equals(code)) {
                return Optional.of(core);
            }
        }
        return Optional.ofNullable(BLOCKS.get(code));
    }

    /** Core resources first in their fixed order, then blocks by code. */
    @Override
    public int compareTo(MarketResource other) {
        int byOrder = Integer.compare(order, other.order);
        return byOrder != 0 ? byOrder : code.compareTo(other.code);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof MarketResource resource && resource.code.equals(code);
    }

    @Override
    public int hashCode() {
        return code.hashCode();
    }

    @Override
    public String toString() {
        return name();
    }
}
