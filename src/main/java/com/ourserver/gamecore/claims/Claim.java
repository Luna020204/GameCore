package com.ourserver.gamecore.claims;

import java.util.Objects;
import java.util.UUID;

/**
 * A stored claim (GC-101). It protects its area while it is active: from {@code createdAt} until
 * {@code expiresAt}, both UTC epoch milliseconds. At the moment it expires protection ends, with no
 * grace period (GDD 2.5).
 */
public record Claim(UUID claimId, UUID owner, ClaimArea area, long createdAt, long expiresAt) {

    public Claim {
        Objects.requireNonNull(claimId, "claimId");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(area, "area");
        if (createdAt < 0 || expiresAt <= createdAt) {
            throw new IllegalArgumentException("A claim must expire after it is created: " + createdAt + " -> " + expiresAt);
        }
    }

    /** Active at {@code now}: created, and not yet expired. Expiry is exclusive. */
    public boolean isActiveAt(long now) {
        return now >= createdAt && now < expiresAt;
    }
}
