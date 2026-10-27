package com.ourserver.gamecore.identity.permission;

/** A module's policies, registered while GameCore starts, before the registry is built. */
@FunctionalInterface
public interface PermissionPolicyProvider {

    void registerAll(PermissionRegistry.Builder builder);
}
