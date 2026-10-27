package com.ourserver.gamecore.identity.permission;

import java.util.Objects;

/**
 * Why an action was denied, as a code for logs and tests. Players see the decision's message,
 * not this code.
 *
 * @param code lowercase words of letters, digits and underscores, optionally separated by dots,
 *             at most {@value #MAX_CODE_LENGTH} characters, for example {@code claim.not_member}
 */
public record DenialReason(String code) {

    public static final int MAX_CODE_LENGTH = 64;

    /** No policy is registered for the action. */
    public static final DenialReason NO_POLICY = new DenialReason("no_policy");

    /** The policy threw or returned nothing, so the permission could not be confirmed. */
    public static final DenialReason CHECK_FAILED = new DenialReason("check_failed");

    /** The request itself was malformed: a missing or invalid action or context, or the wrong target type. */
    public static final DenialReason INVALID_REQUEST = new DenialReason("invalid_request");

    public DenialReason {
        Objects.requireNonNull(code, "code");
        if (code.length() > MAX_CODE_LENGTH || !PermissionIds.REASON_CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("Invalid denial reason code: \"" + code + "\"");
        }
    }
}
