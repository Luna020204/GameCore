package com.ourserver.gamecore.claims;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * An immutable snapshot of a claim and its Managers and Members, as the protection checks see it
 * (GC-103). Built from the database and kept in {@link ClaimIndex}; a change makes a new snapshot.
 *
 * @param members players the owner added, with their role (only {@link ClaimRole#MANAGER} or {@link ClaimRole#MEMBER})
 */
public record ActiveClaim(Claim claim, Map<UUID, ClaimRole> members) {

    public ActiveClaim {
        Objects.requireNonNull(claim, "claim");
        members = Map.copyOf(Objects.requireNonNull(members, "members"));
        members.forEach((player, role) -> {
            if (role != ClaimRole.MANAGER && role != ClaimRole.MEMBER) {
                throw new IllegalArgumentException("Members are managers or members, not " + role);
            }
        });
    }

    /** The role of a player in this claim: owner, a given role, or visitor. */
    public ClaimRole roleOf(UUID player) {
        Objects.requireNonNull(player, "player");
        if (claim.owner().equals(player)) {
            return ClaimRole.OWNER;
        }
        return members.getOrDefault(player, ClaimRole.VISITOR);
    }

    public ActiveClaim withMember(UUID player, ClaimRole role) {
        java.util.HashMap<UUID, ClaimRole> changed = new java.util.HashMap<>(members);
        changed.put(player, role);
        return new ActiveClaim(claim, changed);
    }

    public ActiveClaim withoutMember(UUID player) {
        java.util.HashMap<UUID, ClaimRole> changed = new java.util.HashMap<>(members);
        changed.remove(player);
        return new ActiveClaim(claim, changed);
    }
}
