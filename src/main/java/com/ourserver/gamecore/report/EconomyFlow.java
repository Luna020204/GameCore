package com.ourserver.gamecore.report;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Where money came from and went over a period, read from the ledger (GDD 3.4: only admins see new
 * money issued and taken back; GDD 1: can new players afford their claims).
 *
 * @param minted    money created, by reason (ledger MINT entries)
 * @param sunk      money removed, by reason (ledger SINK entries)
 * @param moved     money moved between wallets, by reason (ledger TRANSFER entries; no net change)
 * @param players   per-player sale income and claim spending, highest total first
 */
record EconomyFlow(List<ReasonTotal> minted, List<ReasonTotal> sunk, List<ReasonTotal> moved,
                   List<PlayerFlow> players) {

    /** Reasons that pay a player for selling to the server. */
    static final Set<String> SALE_REASONS = Set.of("market.sell", "terminal.sell");
    /** Reasons that charge a player for a claim. */
    static final Set<String> CLAIM_REASONS = Set.of("claim.purchase", "claim.renewal", "claim.paper");
    /** Admin adjustments (GDD 6.2) are kept apart from what play produced. */
    static final String ADMIN_PREFIX = "admin.";

    EconomyFlow {
        minted = List.copyOf(minted);
        sunk = List.copyOf(sunk);
        moved = List.copyOf(moved);
        players = List.copyOf(players);
    }

    long mintedMinor(boolean includeAdmin) {
        return sum(minted, includeAdmin);
    }

    long sunkMinor(boolean includeAdmin) {
        return sum(sunk, includeAdmin);
    }

    private static long sum(List<ReasonTotal> totals, boolean includeAdmin) {
        return totals.stream().filter(total -> includeAdmin || !total.isAdmin()).mapToLong(ReasonTotal::minor).sum();
    }

    /** One reason's entries in the period. */
    record ReasonTotal(String reason, long entries, long minor) {

        ReasonTotal {
            Objects.requireNonNull(reason, "reason");
        }

        boolean isAdmin() {
            return reason.startsWith(ADMIN_PREFIX);
        }
    }

    /**
     * One player's sale income and claim spending in the period.
     *
     * @param name the last known name, or the UUID when there is none
     */
    record PlayerFlow(UUID player, String name, long saleIncomeMinor, long claimSpendMinor) {

        PlayerFlow {
            Objects.requireNonNull(player, "player");
            Objects.requireNonNull(name, "name");
        }
    }
}
