package com.ourserver.gamecore.identity.permission;

import java.util.Objects;
import java.util.UUID;

/**
 * Who is acting on what.
 *
 * @param actorId the acting player's UUID; online or offline, no account lookup is done
 * @param target  what the action is done to
 */
public record PermissionContext(UUID actorId, PermissionTarget target) {

    public PermissionContext {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(target, "target");
    }
}
