package com.ourserver.gamecore.sidebar;

import com.ourserver.gamecore.claims.ActiveClaim;
import com.ourserver.gamecore.claims.Claim;
import com.ourserver.gamecore.claims.ClaimExpiryNotifier;
import com.ourserver.gamecore.economy.Money;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/** What the sidebar shows below its title, top line first (MS-108). No Paper API calls; safe on any thread. */
final class SidebarLines {

    /** Shown when a value is unknown: no wallet, a failed or unfinished lookup, no active claim. */
    static final String NONE = "-";

    private SidebarLines() {
    }

    /**
     * @param balance empty when the player has no wallet or it could not be read
     */
    static List<Component> lines(SidebarSettings settings, Optional<Money> balance, ClaimSummary claims, long now) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.empty());
        if (settings.showBalance()) {
            lines.add(line("Balance", balance.map(Money::display).orElse(NONE)));
        }
        if (settings.showClaims()) {
            lines.add(line("Claims", Integer.toString(claims.active())));
        }
        if (settings.showClaimExpiry()) {
            lines.add(line("Expires", claims.firstExpiry().isPresent()
                    ? ClaimExpiryNotifier.timeLeft(claims.firstExpiry().getAsLong() - now) : NONE));
        }
        if (!Component.empty().equals(settings.footer())) {
            lines.add(Component.empty());
            lines.add(settings.footer());
        }
        return List.copyOf(lines);
    }

    private static Component line(String label, String value) {
        return Component.text(label + ": ", NamedTextColor.GRAY).append(Component.text(value, NamedTextColor.WHITE));
    }

    /**
     * The claims a player owns that are active at a moment.
     *
     * @param active      how many
     * @param firstExpiry when the first of them expires, empty when there are none
     */
    record ClaimSummary(int active, OptionalLong firstExpiry) {

        static final ClaimSummary NONE = new ClaimSummary(0, OptionalLong.empty());

        /** From the in-memory claim index's claims of one owner ({@code ClaimIndex.ofOwner}). */
        static ClaimSummary of(Collection<ActiveClaim> owned, long now) {
            int active = 0;
            long first = Long.MAX_VALUE;
            for (ActiveClaim candidate : owned) {
                Claim claim = candidate.claim();
                if (claim.isActiveAt(now)) {
                    active++;
                    first = Math.min(first, claim.expiresAt());
                }
            }
            return active == 0 ? NONE : new ClaimSummary(active, OptionalLong.of(first));
        }
    }
}
