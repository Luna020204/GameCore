package com.ourserver.gamecore.economy;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

/**
 * The resources the server buys (GDD 3.3: in the beta only iron, gold and bone meal). Each has its
 * own price and its own 24-hour supply. Amounts are always counted in raw items: one Tier 1
 * condensed item counts as 576.
 *
 * <p>{@link #code()} is stored in the database and must never change. It matches the compression
 * resource's ID name, so a condensed item and its raw item settle as the same resource.
 */
public enum MarketResource {

    IRON("iron"),
    GOLD("gold"),
    BONE_MEAL("bone_meal");

    private final String code;

    MarketResource(String code) {
        this.code = code;
    }

    /** The stored code: lowercase letters and underscores. */
    public String code() {
        return code;
    }

    /** The resource with this stored code, if any. */
    public static Optional<MarketResource> fromCode(String code) {
        Objects.requireNonNull(code, "code");
        return Arrays.stream(values()).filter(resource -> resource.code.equals(code)).findFirst();
    }
}
