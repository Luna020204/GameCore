package com.ourserver.gamecore.playtest;

/**
 * The steps of the beta play loop (GDD 1, 9.5) whose first time we measure from a player's first
 * join. Some are read from tables that already exist; the rest are recorded by
 * {@link PlaytestListener} into {@code playtest_milestones}.
 */
public enum PlaytestMilestone {

    /** First claim the player owns (bought, starter or admin-made). From {@code claims}. */
    FIRST_CLAIM("first_claim", "claim", false),
    /** First Condensed Bone Meal crafted. Recorded. */
    CONDENSED_BONE_MEAL("condensed_bone_meal", "condensed bone meal", true),
    /** First Auto-Sell Terminal crafted. Recorded. */
    TERMINAL_CRAFTED("terminal_crafted", "terminal crafted", true),
    /** First Auto-Sell Terminal placed. Recorded. */
    TERMINAL_PLACED("terminal_placed", "terminal placed", true),
    /** First manual {@code /sell} paid to the player. From the ledger. */
    MANUAL_SALE("manual_sale", "/sell", false),
    /** First auto-sale income paid to the player as a Payout Recipient. From the ledger. */
    AUTO_SALE("auto_sale", "auto-sale", false),
    /** First claim renewal the player paid for. From the ledger. */
    CLAIM_RENEWAL("claim_renewal", "renewal", false);

    private final String code;
    private final String label;
    private final boolean recorded;

    PlaytestMilestone(String code, String label, boolean recorded) {
        this.code = code;
        this.label = label;
        this.recorded = recorded;
    }

    /** Stored value and CSV column name. */
    public String code() {
        return code;
    }

    /** Short name shown in chat. */
    public String label() {
        return label;
    }

    /** Whether it is stored in {@code playtest_milestones} rather than read from another table. */
    public boolean recorded() {
        return recorded;
    }

    static PlaytestMilestone fromCode(String code) {
        for (PlaytestMilestone milestone : values()) {
            if (milestone.code.equals(code)) {
                return milestone;
            }
        }
        return null;
    }
}
