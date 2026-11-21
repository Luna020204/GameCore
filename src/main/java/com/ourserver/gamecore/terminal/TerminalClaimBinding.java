package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.claims.ActiveClaim;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Which claim a placed terminal belongs to (GDD 4.4): the active claim it was placed in, or none.
 * Kept in the barrel's PDC as {@code terminal_claim}: a claim UUID, or {@value #UNCLAIMED}.
 *
 * <ul>
 *   <li>A terminal of a claim sells only while that claim is active. When the claim expires the
 *       terminal stops, and a new claim over the same ground does not restore it: it still belongs
 *       to the old claim. Breaking it and placing it again registers it afresh.</li>
 *   <li>A terminal placed outside any claim sells wherever it stands.</li>
 * </ul>
 *
 * @param claimId the claim, or null for a terminal placed outside any claim
 */
public record TerminalClaimBinding(UUID claimId) {

    public static final String FIELD = "terminal_claim";
    static final String UNCLAIMED = "none";

    public static TerminalClaimBinding unclaimed() {
        return new TerminalClaimBinding(null);
    }

    /** The binding for a terminal placed where {@code claim} is active, or outside any claim. */
    public static TerminalClaimBinding at(Optional<ActiveClaim> claim) {
        Objects.requireNonNull(claim, "claim");
        return new TerminalClaimBinding(claim.map(active -> active.claim().claimId()).orElse(null));
    }

    public String encode() {
        return claimId == null ? UNCLAIMED : claimId.toString();
    }

    /** Reads a stored value; empty when there is none (a terminal placed before bindings existed) or it is unreadable. */
    public static Optional<TerminalClaimBinding> decode(String stored) {
        if (stored == null) {
            return Optional.empty();
        }
        if (UNCLAIMED.equals(stored)) {
            return Optional.of(unclaimed());
        }
        try {
            UUID id = UUID.fromString(stored);
            return id.toString().equals(stored) ? Optional.of(new TerminalClaimBinding(id)) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * Whether a terminal with this binding may sell at {@code now}, given what its claim is now
     * ({@code boundClaim}, looked up by {@link #claimId()}; empty if it is no longer known).
     */
    public boolean allowsSelling(Optional<ActiveClaim> boundClaim, long now) {
        if (claimId == null) {
            return true;
        }
        return boundClaim.filter(active -> active.claim().claimId().equals(claimId))
                .map(active -> active.claim().isActiveAt(now))
                .orElse(false);
    }
}
