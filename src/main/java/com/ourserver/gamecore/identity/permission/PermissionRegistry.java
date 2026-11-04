package com.ourserver.gamecore.identity.permission;

import net.kyori.adventure.text.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The {@link PermissionService}: one policy per action id, fixed when GameCore starts.
 *
 * <p>Build it once in {@code onEnable} with {@link #builder}; it cannot change afterwards, so it
 * is safe to read from any thread without locking. A check allows only when the action's policy
 * returns an allow. No policy, a malformed request, a policy that throws or returns {@code null}:
 * all deny.
 *
 * <p>Failures thrown by a policy that are caught and turned into a denial: any
 * {@link RuntimeException}, {@link StackOverflowError} (for example runaway recursion) and
 * {@link LinkageError} (for example a missing class). Other errors, such as
 * {@link OutOfMemoryError}, are not caught: the JVM may no longer be in a state where a decision
 * means anything, so they reach the caller.
 *
 * <p>Logging never changes a decision: if writing a log line fails, the decision is returned
 * anyway. Each kind of problem is logged as a WARNING once per action (with the stack trace for a
 * failing policy) and at FINE after that.
 */
public final class PermissionRegistry implements PermissionService {

    /** A check slower than this is logged once per action. The decision is never changed for it. */
    static final long SLOW_CHECK_NANOS = TimeUnit.MILLISECONDS.toNanos(5);

    /** Longest piece of caller-supplied text (an id, a target description) put into a log line. */
    static final int MAX_LOG_TEXT = 120;

    // Warned-once keys are bounded by registered actions in practice; this caps them anyway.
    static final int MAX_WARNED_KEYS = 1024;

    static final Component DENIED_MESSAGE = Component.text("You can't do that.");

    private static final PermissionDecision.Deny NO_POLICY =
            PermissionDecision.deny(DenialReason.NO_POLICY, DENIED_MESSAGE);
    private static final PermissionDecision.Deny CHECK_FAILED =
            PermissionDecision.deny(DenialReason.CHECK_FAILED, DENIED_MESSAGE);
    private static final PermissionDecision.Deny INVALID_REQUEST =
            PermissionDecision.deny(DenialReason.INVALID_REQUEST, DENIED_MESSAGE);

    private final Map<String, Registration<?>> policies;
    private final Logger logger;
    private final LongSupplier nanoTime;
    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    private PermissionRegistry(Map<String, Registration<?>> policies, Logger logger, LongSupplier nanoTime) {
        this.policies = Map.copyOf(policies);
        this.logger = logger;
        this.nanoTime = nanoTime;
    }

    public static Builder builder(Logger logger) {
        return new Builder(logger);
    }

    /** Builds the registry from every module's provider, in order. */
    public static PermissionRegistry create(Logger logger, List<PermissionPolicyProvider> providers) {
        Builder builder = builder(logger);
        for (PermissionPolicyProvider provider : providers) {
            provider.registerAll(builder);
        }
        return builder.build();
    }

    /** The ids of all registered actions. */
    public Set<String> actionIds() {
        return policies.keySet();
    }

    @Override
    public PermissionDecision check(PermissionAction action, PermissionContext context) {
        if (action == null || context == null) {
            warnOnce("invalid_request:null", () -> "Permission check refused: "
                    + (action == null ? "no action" : "no context"), null);
            return INVALID_REQUEST;
        }
        String id;
        try {
            id = action.id();
        } catch (RuntimeException | StackOverflowError | LinkageError e) {
            warnOnce("invalid_request:id_failed", () -> "Permission check refused: id() of "
                    + action.getClass().getName() + " threw", e);
            return INVALID_REQUEST;
        }
        if (!PermissionAction.isValidId(id)) {
            warnOnce("invalid_request:malformed_id", () -> "Permission check refused: malformed action id \""
                    + forLog(id) + "\" from " + action.getClass().getName(), null);
            return INVALID_REQUEST;
        }

        Registration<?> registration = policies.get(id);
        if (registration == null) {
            warnOnce("no_policy:" + id, () -> "Permission denied: no policy is registered for action " + id, null);
            return NO_POLICY;
        }
        PermissionTarget target = context.target();
        if (!registration.targetType().isInstance(target)) {
            warnOnce("invalid_request:target:" + id, () -> "Permission check refused: action " + id + " takes a "
                    + registration.targetType().getName() + " target, got " + target.getClass().getName(), null);
            return INVALID_REQUEST;
        }

        long started = nanoTime.getAsLong();
        PermissionDecision decision;
        try {
            decision = registration.decide(context.actorId(), target, action);
        } catch (RuntimeException | StackOverflowError | LinkageError e) {
            warnOnce("check_failed:" + id, () -> "Permission denied: the policy for " + id + " threw while checking "
                    + context.actorId() + " on " + describe(target), e);
            return CHECK_FAILED;
        }
        if (decision == null) {
            warnOnce("check_failed:" + id, () -> "Permission denied: the policy for " + id + " returned no decision for "
                    + context.actorId() + " on " + describe(target), null);
            return CHECK_FAILED;
        }
        long elapsed = nanoTime.getAsLong() - started;
        if (elapsed > SLOW_CHECK_NANOS) {
            warnOnce("slow:" + id, () -> "The policy for " + id + " took " + TimeUnit.NANOSECONDS.toMillis(elapsed)
                    + " ms. Policies must not block: no database work and no waiting.", null);
        }
        return decision;
    }

    // Logs at WARNING the first time a key is seen, at FINE after that. Never throws (except the
    // errors this class does not catch anywhere), so a broken logger or describe() cannot turn a
    // denial into something else.
    private void warnOnce(String key, Supplier<String> message, Throwable thrown) {
        try {
            boolean first = warned.size() < MAX_WARNED_KEYS && warned.add(key);
            if (first) {
                logger.log(Level.WARNING, message.get(), thrown);
            } else if (logger.isLoggable(Level.FINE)) {
                logger.log(Level.FINE, message.get());
            }
        } catch (RuntimeException | StackOverflowError | LinkageError ignored) {
            // The decision stands without its log line.
        }
    }

    private static String describe(PermissionTarget target) {
        String type = target.getClass().getSimpleName();
        try {
            return type + " " + forLog(target.describe());
        } catch (RuntimeException | StackOverflowError | LinkageError e) {
            return type + " (describe() threw " + e.getClass().getName() + ")";
        }
    }

    /**
     * Makes caller-supplied text safe for one log line: control characters (line breaks, tabs,
     * escape sequences) and invisible formatting characters become {@code ?}, and anything past
     * {@value #MAX_LOG_TEXT} characters is cut off with a note of the full length.
     */
    static String forLog(String text) {
        if (text == null) {
            return "null";
        }
        StringBuilder safe = new StringBuilder(Math.min(text.length(), MAX_LOG_TEXT) + 16);
        int count = 0;
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            i += Character.charCount(codePoint);
            if (count == MAX_LOG_TEXT) {
                return safe.append("...(").append(text.codePointCount(0, text.length())).append(" chars)").toString();
            }
            boolean unsafe = Character.isISOControl(codePoint)
                    || Character.getType(codePoint) == Character.FORMAT
                    || Character.getType(codePoint) == Character.LINE_SEPARATOR
                    || Character.getType(codePoint) == Character.PARAGRAPH_SEPARATOR
                    || Character.getType(codePoint) == Character.SURROGATE;
            if (unsafe) {
                safe.append('?');
            } else {
                safe.appendCodePoint(codePoint);
            }
            count++;
        }
        return safe.toString();
    }

    private record Registration<T extends PermissionTarget>(Class<T> targetType, PermissionPolicy<? super T> policy) {

        PermissionDecision decide(UUID actorId, PermissionTarget target, PermissionAction action) {
            return policy.decide(actorId, targetType.cast(target), action);
        }
    }

    /** Collects policies during startup. Not thread-safe; use it from one thread, then build once. */
    public static final class Builder {

        private final Logger logger;
        private final Map<String, Registration<?>> policies = new LinkedHashMap<>();
        private boolean built;

        private Builder(Logger logger) {
            this.logger = Objects.requireNonNull(logger, "logger");
        }

        /**
         * Registers the policy for {@code action}, applied to targets of {@code targetType}.
         *
         * @throws IllegalArgumentException if the action id is malformed, or a policy is already
         *     registered for the same id (by any action object or class)
         * @throws IllegalStateException    if the registry was already built
         */
        public <T extends PermissionTarget> Builder register(PermissionAction action, Class<T> targetType,
                                                             PermissionPolicy<? super T> policy) {
            checkNotBuilt();
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(targetType, "targetType");
            Objects.requireNonNull(policy, "policy");
            String id = action.id();
            if (!PermissionAction.isValidId(id)) {
                throw new IllegalArgumentException("Invalid permission action id: \"" + forLog(id) + "\" from "
                        + action.getClass().getName());
            }
            Registration<?> existing = policies.putIfAbsent(id, new Registration<>(targetType, policy));
            if (existing != null) {
                throw new IllegalArgumentException("Duplicate permission action id: " + id
                        + " (a policy for " + existing.targetType().getName() + " targets is already registered)");
            }
            return this;
        }

        public PermissionRegistry build() {
            return build(System::nanoTime);
        }

        // For tests: a clock for the slow-check warning.
        PermissionRegistry build(LongSupplier nanoTime) {
            checkNotBuilt();
            built = true;
            return new PermissionRegistry(policies, logger, nanoTime);
        }

        private void checkNotBuilt() {
            if (built) {
                throw new IllegalStateException("The permission registry was already built; register policies before"
                        + " build(), while GameCore starts");
            }
        }
    }
}
