package com.ourserver.gamecore.claims;

import java.util.Objects;
import java.util.Optional;

/**
 * What a player may do in a claim (GC-103, GDD 2.6). The owner is the claim's owner; Managers and
 * Members are added by the owner. Everyone else is a Visitor.
 *
 * <p>The GDD fixes terminal rights per role; the building rights below are this implementation's
 * reading of it (docs/claims.md): Owner and Manager build and use everything, a Member opens
 * containers (terminal stock included) and uses doors, buttons and the like, but does not build.
 */
public enum ClaimRole {
    OWNER,
    MANAGER,
    MEMBER,
    VISITOR;

    /** Whether this role may do {@code action} inside an active claim. */
    public boolean allows(ClaimAction action) {
        Objects.requireNonNull(action, "action");
        return switch (this) {
            case OWNER, MANAGER -> true;
            case MEMBER -> action == ClaimAction.OPEN_CONTAINER || action == ClaimAction.USE_BLOCK;
            case VISITOR -> false;
        };
    }

    /** The stored name of a role an owner can give: {@code manager} or {@code member}. */
    public String code() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    /** A role an owner can give, from its code; empty for anything else, owner and visitor included. */
    public static Optional<ClaimRole> grantable(String code) {
        Objects.requireNonNull(code, "code");
        return switch (code.toLowerCase(java.util.Locale.ROOT)) {
            case "manager" -> Optional.of(MANAGER);
            case "member" -> Optional.of(MEMBER);
            default -> Optional.empty();
        };
    }
}
