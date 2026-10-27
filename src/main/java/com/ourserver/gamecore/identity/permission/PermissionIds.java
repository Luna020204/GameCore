package com.ourserver.gamecore.identity.permission;

import java.util.regex.Pattern;

/** Id formats shared by actions and denial reasons. */
final class PermissionIds {

    // "claim.break_block": at least two dot-separated words.
    static final Pattern ACTION_ID = Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+");

    // "no_policy" or "claim.not_member": one or more dot-separated words.
    static final Pattern REASON_CODE = Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");

    private PermissionIds() {
    }
}
