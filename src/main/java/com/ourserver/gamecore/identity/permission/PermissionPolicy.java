package com.ourserver.gamecore.identity.permission;

import java.util.UUID;

/**
 * Decides one action for targets of type {@code T}. Registered once at startup with
 * {@link PermissionRegistry.Builder#register}.
 *
 * <p>Called from any thread, possibly many at once, and on the main thread in game events. It
 * must be quick and thread-safe, must not touch the database or wait for anything, and must not
 * use the Bukkit world API (see the package documentation). Returning {@code null} or throwing
 * denies the action.
 */
@FunctionalInterface
public interface PermissionPolicy<T extends PermissionTarget> {

    PermissionDecision decide(UUID actorId, T target, PermissionAction action);
}
