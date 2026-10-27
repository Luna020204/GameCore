package com.ourserver.gamecore.identity.permission;

/**
 * Something a player may or may not be allowed to do, such as breaking a block in a claim.
 *
 * <p>Actions are identified by {@link #id()} alone: two objects with the same id are the same
 * action, whatever their class. Modules usually declare their actions as enum constants.
 *
 * <p>The id is a logical name used to find the policy. It is not a security boundary and does not
 * prove anything about the caller: any code can create an action with any id. Policies decide
 * from the actor UUID, the target and their own permission data.
 */
public interface PermissionAction {

    /** Longest action id, in characters. */
    int MAX_ID_LENGTH = 64;

    /**
     * The action's id: lowercase words of letters, digits and underscores, separated by dots,
     * starting with the module, for example {@code claim.break_block}. At least one dot.
     */
    String id();

    /** Whether {@code id} is a well-formed action id. */
    static boolean isValidId(String id) {
        return id != null && id.length() <= MAX_ID_LENGTH && PermissionIds.ACTION_ID.matcher(id).matches();
    }
}
