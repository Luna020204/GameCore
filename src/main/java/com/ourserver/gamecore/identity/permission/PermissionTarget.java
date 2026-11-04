package com.ourserver.gamecore.identity.permission;

/**
 * What an action is done to, such as a claim or a terminal. Each module defines its own target
 * types and puts in them everything its policy needs, read on the main thread by the caller.
 *
 * <p>Targets should be immutable.
 */
public interface PermissionTarget {

    /**
     * A short description for server logs only, such as {@code claim 42}. Never shown to players.
     * It is only called when something is logged, never on a normal check; if it throws or
     * returns something odd, the log line says so and the decision is unaffected.
     */
    String describe();
}
