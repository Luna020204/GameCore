package com.ourserver.gamecore.identity.permission;

/** The shared permission check. */
public interface PermissionService {

    /**
     * Decides whether {@code context.actorId()} may do {@code action} to {@code context.target()}.
     *
     * <p>Safe to call from any thread, including the main thread: it does no database work and
     * does not wait. It does not throw for a bad request; anything it cannot confirm is denied.
     * Only an explicit allow from the action's policy allows; there is no bypass.
     *
     * <p>Callers let the protected action happen only on an allow, and block it in every other
     * case, including when this call throws. It can throw only for errors it does not catch, such
     * as {@link OutOfMemoryError}; in that state no decision can be guaranteed.
     */
    PermissionDecision check(PermissionAction action, PermissionContext context);
}
