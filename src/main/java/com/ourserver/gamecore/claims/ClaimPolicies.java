package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.identity.permission.DenialReason;
import com.ourserver.gamecore.identity.permission.PermissionDecision;
import com.ourserver.gamecore.identity.permission.PermissionPolicyProvider;
import com.ourserver.gamecore.identity.permission.PermissionRegistry;
import com.ourserver.gamecore.identity.permission.PermissionTarget;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.Objects;
import java.util.UUID;

/**
 * The claim protection policies (GC-103) for the GC-003 permission service. Stateless: the caller
 * looks the claim up in {@link ClaimIndex} on the main thread and passes it in a {@link Target}, as
 * the permission rules require (no database, no world access, no waiting inside a policy).
 */
public final class ClaimPolicies {

    static final DenialReason NOT_ALLOWED = new DenialReason("claim.not_allowed");

    private ClaimPolicies() {
    }

    /** The provider to add to GameCore's policy providers. */
    public static PermissionPolicyProvider provider() {
        return builder -> register(builder);
    }

    static void register(PermissionRegistry.Builder builder) {
        for (ClaimAction action : ClaimAction.values()) {
            builder.register(action, Target.class, (actorId, target, ignored) -> decide(actorId, target, action));
        }
    }

    static PermissionDecision decide(UUID actor, Target target, ClaimAction action) {
        if (target.claim() == null || !target.claim().claim().isActiveAt(target.now())) {
            return PermissionDecision.allow(); // unclaimed or expired land is not protected
        }
        if (target.claim().roleOf(actor).allows(action)) {
            return PermissionDecision.allow();
        }
        return PermissionDecision.deny(NOT_ALLOWED,
                Component.text("This land is claimed. You can't do that here.", NamedTextColor.RED));
    }

    /**
     * What is being acted on: the claim over that block (null for unclaimed land) at {@code now}.
     */
    public record Target(ActiveClaim claim, long now) implements PermissionTarget {

        @Override
        public String describe() {
            return claim == null ? "unclaimed land" : "claim " + claim.claim().claimId();
        }
    }

    /** Whether a check allowed the action; anything but an explicit allow counts as no. */
    static boolean allowed(PermissionDecision decision) {
        return Objects.requireNonNull(decision, "decision") instanceof PermissionDecision.Allow;
    }
}
