package com.ourserver.gamecore.compression;

/**
 * Compression tiers and how much raw resource one condensed item stands for.
 *
 * <ul>
 *   <li>Tier 1: 576 raw items.</li>
 *   <li>Tier 2: 576 Tier 1 items, so 331,776 raw items.</li>
 *   <li>Tier 3: 4 Tier 2 items plus a boss material, so 1,327,104 raw items
 *       and the boss material, which has no raw equivalent.</li>
 * </ul>
 *
 * Only enabled tiers can be crafted. The first beta enables Tier 1 only;
 * Tier 2 and 3 are defined so the data model already covers them.
 */
public enum CompressionTier {

    TIER_1(1, 576, false, true),
    TIER_2(2, 576, false, false),
    TIER_3(3, 4, true, false);

    private final int level;
    private final int inputAmount;
    private final boolean requiresBossMaterial;
    private final boolean enabled;

    CompressionTier(int level, int inputAmount, boolean requiresBossMaterial, boolean enabled) {
        this.level = level;
        this.inputAmount = inputAmount;
        this.requiresBossMaterial = requiresBossMaterial;
        this.enabled = enabled;
    }

    public int level() {
        return level;
    }

    /** How many items of the tier below (raw items for Tier 1) one item of this tier consumes. */
    public int inputAmount() {
        return inputAmount;
    }

    public boolean requiresBossMaterial() {
        return requiresBossMaterial;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** The tier this one is made from, or null for Tier 1, which is made from raw items. */
    public CompressionTier previous() {
        return level == 1 ? null : values()[ordinal() - 1];
    }

    /** Raw items one item of this tier stands for. Boss materials are not counted. */
    public long rawAmount() {
        CompressionTier previous = previous();
        return previous == null ? inputAmount : inputAmount * previous.rawAmount();
    }
}
