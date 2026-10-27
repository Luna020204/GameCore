/**
 * The shared allow/deny permission check every feature module uses.
 *
 * <p>A module defines its {@link com.ourserver.gamecore.identity.permission.PermissionAction actions}
 * and {@link com.ourserver.gamecore.identity.permission.PermissionTarget targets}, and registers one
 * {@link com.ourserver.gamecore.identity.permission.PermissionPolicy policy} per action at startup.
 * Anything without a policy, and any policy that fails, is denied.
 *
 * <p>Rules for policies:
 * <ul>
 *   <li>{@code check} may be called from any thread, including the server's main thread in block
 *       events. A policy must return quickly and must be thread-safe: read immutable snapshots or
 *       concurrent structures only.</li>
 *   <li>No database work and no waiting: never call {@code DatabaseManager.submit},
 *       {@code inTransaction}, {@code Future.get}, {@code join} or {@code Thread.sleep}. Data from
 *       the database is loaded ahead of time into memory; if it is not ready, deny.</li>
 *   <li>No Bukkit world API. Whatever the policy needs from the world is put into the target by
 *       the caller, on the main thread.</li>
 * </ul>
 * The synchronous return types only make blocking unnatural; they cannot stop a policy that
 * blocks anyway. A check that takes longer than 5 ms is logged once per action to catch that.
 *
 * <p>What this is not:
 * <ul>
 *   <li>An action id is a logical name for looking up the policy, not a security boundary. Any
 *       code in the server can build an action with any id; the id says nothing about who made the
 *       request. The policy must check the actor UUID, the target and its own permission data
 *       itself, and must not trust anything else the caller claims.</li>
 *   <li>A guarantee under a broken JVM. Policy failures that are caught ({@link RuntimeException},
 *       {@link StackOverflowError}, {@link LinkageError}) are denied, but an
 *       {@link OutOfMemoryError} or other {@link VirtualMachineError} passes through
 *       {@code check}, and then no denial can be promised.</li>
 * </ul>
 *
 * <p>For callers: protect by default. An event handler lets the protected action happen only
 * when {@code check} returned an allow, and cancels it otherwise, including when anything on the
 * way throws. Never write "cancel if denied"; write "proceed only if allowed".
 */
package com.ourserver.gamecore.identity.permission;
