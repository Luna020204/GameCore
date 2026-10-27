package com.ourserver.gamecore.identity.permission;

import net.kyori.adventure.text.Component;

import java.util.Objects;

/** The outcome of a permission check: allowed, or denied with a reason and a message for the player. */
public sealed interface PermissionDecision permits PermissionDecision.Allow, PermissionDecision.Deny {

    /** The shared allow decision. */
    static Allow allow() {
        return Allow.INSTANCE;
    }

    static Deny deny(DenialReason reason, Component message) {
        return new Deny(reason, message);
    }

    boolean allowed();

    /** The action may go ahead. */
    record Allow() implements PermissionDecision {

        private static final Allow INSTANCE = new Allow();

        @Override
        public boolean allowed() {
            return true;
        }
    }

    /**
     * The action may not go ahead.
     *
     * @param reason  why, for logs and tests
     * @param message what to tell the player
     */
    record Deny(DenialReason reason, Component message) implements PermissionDecision {

        public Deny {
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(message, "message");
        }

        @Override
        public boolean allowed() {
            return false;
        }
    }
}
