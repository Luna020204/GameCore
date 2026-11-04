package com.ourserver.gamecore.identity.permission;

import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PermissionRegistryTest {

    private static final UUID ACTOR = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final Box BOX = new Box("alpha");
    private static final PermissionContext ON_BOX = new PermissionContext(ACTOR, BOX);
    private static final Component NOT_YOURS = Component.text("Not your box.");
    private static final DenialReason NOT_OWNER = new DenialReason("test.not_owner");

    private final Logger logger = Logger.getLogger(PermissionRegistryTest.class.getName() + "." + UUID.randomUUID());
    private final List<LogRecord> logs = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void captureLogs() {
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logs.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
    }

    // --- decisions from policies ---

    @Test
    void policyAllowIsReturnedAsIs() {
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, Box.class, (actor, box, action) -> PermissionDecision.allow())
                .build();

        assertSame(PermissionDecision.allow(), registry.check(TestAction.OPEN, ON_BOX));
    }

    @Test
    void policyDenyIsReturnedUnchanged() {
        PermissionDecision.Deny deny = PermissionDecision.deny(NOT_OWNER, NOT_YOURS);
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, Box.class, (actor, box, action) -> deny)
                .build();

        assertSame(deny, registry.check(TestAction.OPEN, ON_BOX));
    }

    @Test
    void policyReceivesTheActorTargetAndAction() {
        List<Object> seen = new ArrayList<>();
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, Box.class, (actor, box, action) -> {
                    seen.add(actor);
                    seen.add(box);
                    seen.add(action);
                    return PermissionDecision.allow();
                })
                .build();

        registry.check(TestAction.OPEN, ON_BOX);

        assertEquals(List.of(ACTOR, BOX, TestAction.OPEN), seen);
    }

    @Test
    void policyCanDecideFromTheTarget() {
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, Box.class, (actor, box, action) -> box.name().equals("alpha")
                        ? PermissionDecision.allow() : PermissionDecision.deny(NOT_OWNER, NOT_YOURS))
                .build();

        assertTrue(registry.check(TestAction.OPEN, ON_BOX).allowed());
        assertFalse(registry.check(TestAction.OPEN, new PermissionContext(ACTOR, new Box("beta"))).allowed());
    }

    // --- identity by id ---

    @Test
    void differentActionObjectsWithTheSameIdShareThePolicy() {
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, Box.class, (actor, box, action) -> PermissionDecision.allow())
                .build();

        assertTrue(registry.check(new IdAction("test.open"), ON_BOX).allowed());
        assertTrue(registry.check(new IdAction(new String("test.open")), ON_BOX).allowed());
        assertTrue(registry.check(() -> "test.open", ON_BOX).allowed());
    }

    @Test
    void duplicateRegistrationIsRefusedWhateverTheActionObject() {
        PermissionRegistry.Builder builder = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, Box.class, (actor, box, action) -> PermissionDecision.allow());

        for (PermissionAction same : List.of(TestAction.OPEN, new IdAction("test.open"), (PermissionAction) () -> "test.open")) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> builder.register(same, Box.class, (actor, box, action) -> PermissionDecision.allow()));
            assertTrue(e.getMessage().startsWith("Duplicate permission action id: test.open"), e.getMessage());
        }
        // Another target type does not make it a different action either.
        assertThrows(IllegalArgumentException.class,
                () -> builder.register(new IdAction("test.open"), Crate.class, (actor, crate, action) -> PermissionDecision.allow()));
        assertEquals(Set.of("test.open"), builder.build().actionIds());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "open", "Test.open", "test.Open", "test open", "test..open", ".test", "test.",
            "test.open\n", "1test.open", "test.open-now", "test/open"})
    void malformedIdsAreRefusedAtRegistrationAndDeniedAtCheck(String id) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> PermissionRegistry.builder(logger)
                .register(new IdAction(id), Box.class, (actor, box, action) -> PermissionDecision.allow()));
        assertTrue(e.getMessage().startsWith("Invalid permission action id"), e.getMessage());

        PermissionRegistry empty = PermissionRegistry.builder(logger).build();
        assertDenied(DenialReason.INVALID_REQUEST, empty.check(new IdAction(id), ON_BOX));
    }

    @Test
    void idLengthLimitIsSixtyFour() {
        String longest = "a." + "b".repeat(62);
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(new IdAction(longest), Box.class, (actor, box, action) -> PermissionDecision.allow())
                .build();

        assertTrue(registry.check(new IdAction(longest), ON_BOX).allowed());
        assertThrows(IllegalArgumentException.class, () -> PermissionRegistry.builder(logger)
                .register(new IdAction(longest + "c"), Box.class, (actor, box, action) -> PermissionDecision.allow()));
        assertDenied(DenialReason.INVALID_REQUEST, registry.check(new IdAction(longest + "c"), ON_BOX));
    }

    // --- default deny ---

    @Test
    void emptyRegistryDeniesEverythingWithNoPolicy() {
        PermissionRegistry empty = PermissionRegistry.create(logger, List.of());

        assertEquals(Set.of(), empty.actionIds());
        for (TestAction action : TestAction.values()) {
            PermissionDecision decision = empty.check(action, ON_BOX);
            assertDenied(DenialReason.NO_POLICY, decision);
            assertEquals(PermissionRegistry.DENIED_MESSAGE, ((PermissionDecision.Deny) decision).message());
        }
    }

    @Test
    void unregisteredActionIsDeniedNextToRegisteredOnes() {
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, Box.class, (actor, box, action) -> PermissionDecision.allow())
                .build();

        assertDenied(DenialReason.NO_POLICY, registry.check(TestAction.BREAK, ON_BOX));
        assertTrue(logged(Level.WARNING, "no policy is registered for action test.break"));
    }

    @Test
    void providersRegisterInOrder() {
        PermissionRegistry registry = PermissionRegistry.create(logger, List.of(
                builder -> builder.register(TestAction.OPEN, Box.class, (a, b, c) -> PermissionDecision.allow()),
                builder -> builder.register(TestAction.BREAK, Box.class, (a, b, c) -> PermissionDecision.allow())));

        assertEquals(Set.of("test.open", "test.break"), registry.actionIds());
        assertThrows(IllegalArgumentException.class, () -> PermissionRegistry.create(logger, List.of(
                builder -> builder.register(TestAction.OPEN, Box.class, (a, b, c) -> PermissionDecision.allow()),
                builder -> builder.register(new IdAction("test.open"), Box.class, (a, b, c) -> PermissionDecision.allow()))));
    }

    // --- invalid requests ---

    @Test
    void missingActionOrContextIsDeniedWithoutThrowing() {
        PermissionRegistry registry = allowingOpen();

        assertDenied(DenialReason.INVALID_REQUEST, registry.check(null, ON_BOX));
        assertDenied(DenialReason.INVALID_REQUEST, registry.check(TestAction.OPEN, null));
        assertDenied(DenialReason.INVALID_REQUEST, registry.check(null, null));
    }

    @Test
    void actionWhoseIdThrowsIsDenied() {
        PermissionRegistry registry = allowingOpen();
        PermissionAction broken = () -> {
            throw new IllegalStateException("no id");
        };

        assertDenied(DenialReason.INVALID_REQUEST, registry.check(broken, ON_BOX));
        assertDenied(DenialReason.INVALID_REQUEST, registry.check(() -> null, ON_BOX));
    }

    @Test
    void wrongTargetTypeIsDeniedWithoutRunningThePolicy() {
        AtomicInteger calls = new AtomicInteger();
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, Box.class, (actor, box, action) -> {
                    calls.incrementAndGet();
                    return PermissionDecision.allow();
                })
                .build();

        assertDenied(DenialReason.INVALID_REQUEST, registry.check(TestAction.OPEN, new PermissionContext(ACTOR, new Crate())));
        assertEquals(0, calls.get());
        assertTrue(logged(Level.WARNING, "takes a " + Box.class.getName() + " target"));
    }

    @Test
    void subtypeOfTheTargetTypeIsAccepted() {
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, PermissionTarget.class, (actor, target, action) -> PermissionDecision.allow())
                .build();

        assertTrue(registry.check(TestAction.OPEN, ON_BOX).allowed());
        assertTrue(registry.check(TestAction.OPEN, new PermissionContext(ACTOR, new Crate())).allowed());
    }

    // --- failing policies ---

    @Test
    void policyExceptionIsCheckFailed() {
        PermissionRegistry registry = policy((actor, box, action) -> {
            throw new IllegalStateException("cache not loaded");
        });

        assertDenied(DenialReason.CHECK_FAILED, registry.check(TestAction.OPEN, ON_BOX));
        LogRecord warning = onlyWarning();
        assertTrue(warning.getMessage().contains("the policy for test.open threw while checking " + ACTOR + " on Box box alpha"),
                warning.getMessage());
        assertTrue(warning.getThrown() instanceof IllegalStateException);
    }

    @Test
    void policyReturningNullIsCheckFailed() {
        PermissionRegistry registry = policy((actor, box, action) -> null);

        assertDenied(DenialReason.CHECK_FAILED, registry.check(TestAction.OPEN, ON_BOX));
        assertTrue(logged(Level.WARNING, "returned no decision"));
    }

    @Test
    void stackOverflowAndLinkageErrorsAreCheckFailed() {
        PermissionRegistry overflow = policy(new PermissionPolicy<>() {
            @Override
            public PermissionDecision decide(UUID actor, Box box, PermissionAction action) {
                return decide(actor, box, action); // runaway recursion
            }
        });
        PermissionRegistry missingClass = policy((actor, box, action) -> {
            throw new NoClassDefFoundError("com/example/Missing");
        });
        PermissionRegistry badLink = policy((actor, box, action) -> {
            throw new IncompatibleClassChangeError("simulated");
        });

        assertDenied(DenialReason.CHECK_FAILED, overflow.check(TestAction.OPEN, ON_BOX));
        assertDenied(DenialReason.CHECK_FAILED, missingClass.check(TestAction.OPEN, ON_BOX));
        assertDenied(DenialReason.CHECK_FAILED, badLink.check(TestAction.OPEN, ON_BOX));
    }

    @Test
    void outOfMemoryAndOtherVirtualMachineErrorsReachTheCaller() {
        PermissionRegistry oom = policy((actor, box, action) -> {
            throw new OutOfMemoryError("simulated");
        });
        PermissionRegistry internal = policy((actor, box, action) -> {
            throw new InternalError("simulated");
        });

        assertThrows(OutOfMemoryError.class, () -> oom.check(TestAction.OPEN, ON_BOX));
        assertThrows(InternalError.class, () -> internal.check(TestAction.OPEN, ON_BOX));
    }

    @Test
    void failingLoggerDoesNotChangeTheDecision() {
        Logger broken = Logger.getLogger(PermissionRegistryTest.class.getName() + ".broken." + UUID.randomUUID());
        broken.setUseParentHandlers(false);
        broken.setLevel(Level.ALL);
        broken.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                throw new IllegalStateException("log disk full");
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        AtomicLong clock = new AtomicLong();
        PermissionRegistry registry = PermissionRegistry.builder(broken)
                .register(TestAction.OPEN, Box.class, (actor, box, action) -> {
                    throw new IllegalStateException("policy bug");
                })
                .register(TestAction.BREAK, Box.class, (actor, box, action) -> {
                    clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(50)); // slow, so a warning is attempted
                    return PermissionDecision.allow();
                })
                .build(clock::get);

        for (int i = 0; i < 3; i++) {
            assertDenied(DenialReason.CHECK_FAILED, registry.check(TestAction.OPEN, ON_BOX));
            assertDenied(DenialReason.NO_POLICY, registry.check(new IdAction("test.unknown"), ON_BOX));
            assertDenied(DenialReason.INVALID_REQUEST, registry.check(null, ON_BOX));
            assertTrue(registry.check(TestAction.BREAK, ON_BOX).allowed());
        }
    }

    // --- target descriptions in logs ---

    @Test
    void describeIsNotCalledOnNormalChecks() {
        AtomicInteger described = new AtomicInteger();
        PermissionTarget counted = () -> {
            described.incrementAndGet();
            return "counted";
        };
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, PermissionTarget.class, (actor, target, action) -> PermissionDecision.allow())
                .register(TestAction.BREAK, PermissionTarget.class,
                        (actor, target, action) -> PermissionDecision.deny(NOT_OWNER, NOT_YOURS))
                .build();

        for (int i = 0; i < 100; i++) {
            registry.check(TestAction.OPEN, new PermissionContext(ACTOR, counted));
            registry.check(TestAction.BREAK, new PermissionContext(ACTOR, counted));
            registry.check(new IdAction("test.unknown"), new PermissionContext(ACTOR, counted));
        }

        assertEquals(0, described.get());
    }

    @Test
    void describeThatThrowsDoesNotBreakTheDecisionOrTheLog() {
        PermissionTarget broken = new PermissionTarget() {
            @Override
            public String describe() {
                throw new IllegalStateException("no name");
            }
        };
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, PermissionTarget.class, (actor, target, action) -> {
                    throw new IllegalArgumentException("policy bug");
                })
                .build();

        assertDenied(DenialReason.CHECK_FAILED, registry.check(TestAction.OPEN, new PermissionContext(ACTOR, broken)));
        assertTrue(onlyWarning().getMessage().contains("(describe() threw java.lang.IllegalStateException)"));
    }

    @Test
    void targetDescriptionInLogsIsOneShortLine() {
        String hostile = "line1\nline2\r\u001b[31mred‮evil " + "x".repeat(500);
        PermissionTarget target = () -> hostile;
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, PermissionTarget.class, (actor, t, action) -> null)
                .build();

        registry.check(TestAction.OPEN, new PermissionContext(ACTOR, target));

        String message = onlyWarning().getMessage();
        assertFalse(message.contains("\n") || message.contains("\r") || message.contains("\u001b")
                || message.contains("‮") || message.contains(" "), message);
        assertTrue(message.contains("line1?line2??[31mred?evil?"), message);
        assertTrue(message.contains("...(" + hostile.length() + " chars)"), message);
        assertTrue(message.length() < 400, "message length " + message.length());
    }

    @Test
    void forLogKeepsOrdinaryTextAndCutsLongText() {
        assertEquals("claim 42 (Steve's base)", PermissionRegistry.forLog("claim 42 (Steve's base)"));
        assertEquals("null", PermissionRegistry.forLog(null));
        assertEquals("a".repeat(PermissionRegistry.MAX_LOG_TEXT), PermissionRegistry.forLog("a".repeat(PermissionRegistry.MAX_LOG_TEXT)));
        assertEquals("a".repeat(PermissionRegistry.MAX_LOG_TEXT) + "...(121 chars)",
                PermissionRegistry.forLog("a".repeat(PermissionRegistry.MAX_LOG_TEXT + 1)));
        assertEquals("😀 ok", PermissionRegistry.forLog("😀 ok"));
        assertEquals("?", PermissionRegistry.forLog("\uD800")); // lone surrogate
    }

    @Test
    void malformedIdInLogsIsCleaned() {
        PermissionRegistry registry = PermissionRegistry.builder(logger).build();

        registry.check(new IdAction("evil\nid" + "z".repeat(300)), ON_BOX);

        String message = onlyWarning().getMessage();
        assertFalse(message.contains("\n"), message);
        assertTrue(message.contains("evil?id"), message);
        assertTrue(message.contains("...(307 chars)"), message);
    }

    // --- warning frequency ---

    @Test
    void eachProblemIsWarnedOncePerActionThenLoggedAtFine() {
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, Box.class, (actor, box, action) -> {
                    throw new IllegalStateException("bug");
                })
                .build();

        for (int i = 0; i < 5; i++) {
            registry.check(TestAction.OPEN, ON_BOX);
            registry.check(TestAction.BREAK, ON_BOX);
        }

        assertEquals(2, count(Level.WARNING));
        assertEquals(8, count(Level.FINE));
        assertEquals(1, logs.stream().filter(r -> r.getThrown() != null).count(), "stack trace only once");
    }

    @Test
    void concurrentFailuresWarnExactlyOnce() throws Exception {
        PermissionRegistry registry = policy((actor, box, action) -> {
            throw new IllegalStateException("bug");
        });
        ExecutorService threads = Executors.newFixedThreadPool(16);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<PermissionDecision>> results = new ArrayList<>();
            for (int i = 0; i < 1_000; i++) {
                results.add(threads.submit(() -> {
                    start.await();
                    return registry.check(TestAction.OPEN, ON_BOX);
                }));
            }
            start.countDown();
            for (Future<PermissionDecision> result : results) {
                assertDenied(DenialReason.CHECK_FAILED, result.get(30, TimeUnit.SECONDS));
            }
        } finally {
            threads.shutdownNow();
        }

        assertEquals(1, count(Level.WARNING));
        assertEquals(999, count(Level.FINE));
    }

    @Test
    void concurrentChecksGiveConsistentDecisions() throws Exception {
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, Box.class, (actor, box, action) -> box.name().length() % 2 == 0
                        ? PermissionDecision.allow() : PermissionDecision.deny(NOT_OWNER, NOT_YOURS))
                .build();
        ExecutorService threads = Executors.newFixedThreadPool(32);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 10_000; i++) {
                String name = "b".repeat(1 + i % 7);
                results.add(threads.submit(() -> registry.check(TestAction.OPEN,
                        new PermissionContext(ACTOR, new Box(name))).allowed() == (name.length() % 2 == 0)));
            }
            for (Future<Boolean> result : results) {
                assertTrue(result.get(30, TimeUnit.SECONDS));
            }
        } finally {
            threads.shutdownNow();
        }
    }

    // --- slow checks ---

    @Test
    void slowCheckIsWarnedOncePerActionAndKeepsItsDecision() {
        AtomicLong clock = new AtomicLong();
        PermissionDecision.Deny deny = PermissionDecision.deny(NOT_OWNER, NOT_YOURS);
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, Box.class, (actor, box, action) -> {
                    clock.addAndGet(PermissionRegistry.SLOW_CHECK_NANOS + 1);
                    return PermissionDecision.allow();
                })
                .register(TestAction.BREAK, Box.class, (actor, box, action) -> {
                    clock.addAndGet(PermissionRegistry.SLOW_CHECK_NANOS + 1);
                    return deny;
                })
                .build(clock::get);

        for (int i = 0; i < 3; i++) {
            assertSame(PermissionDecision.allow(), registry.check(TestAction.OPEN, ON_BOX));
            assertSame(deny, registry.check(TestAction.BREAK, ON_BOX));
        }

        assertEquals(2, count(Level.WARNING));
        assertTrue(logged(Level.WARNING, "The policy for test.open took 5 ms. Policies must not block"));
    }

    @Test
    void checkAtTheLimitIsNotSlow() {
        AtomicLong clock = new AtomicLong();
        PermissionRegistry registry = PermissionRegistry.builder(logger)
                .register(TestAction.OPEN, Box.class, (actor, box, action) -> {
                    clock.addAndGet(PermissionRegistry.SLOW_CHECK_NANOS);
                    return PermissionDecision.allow();
                })
                .build(clock::get);

        registry.check(TestAction.OPEN, ON_BOX);

        assertEquals(0, count(Level.WARNING));
    }

    // --- immutability ---

    @Test
    void builderCannotBeUsedAfterBuild() {
        PermissionRegistry.Builder builder = PermissionRegistry.builder(logger);
        PermissionRegistry registry = builder.build();

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> builder.register(TestAction.OPEN, Box.class, (actor, box, action) -> PermissionDecision.allow()));
        assertTrue(e.getMessage().contains("already built"));
        assertThrows(IllegalStateException.class, builder::build);
        assertDenied(DenialReason.NO_POLICY, registry.check(TestAction.OPEN, ON_BOX));
    }

    @Test
    void registeredIdsCannotBeChanged() {
        PermissionRegistry registry = allowingOpen();

        assertThrows(UnsupportedOperationException.class, () -> registry.actionIds().add("test.break"));
        assertThrows(UnsupportedOperationException.class, () -> registry.actionIds().remove("test.open"));
    }

    @Test
    void registrationArgumentsMustNotBeNull() {
        PermissionRegistry.Builder builder = PermissionRegistry.builder(logger);

        assertThrows(NullPointerException.class, () -> builder.register(null, Box.class, (a, b, c) -> PermissionDecision.allow()));
        assertThrows(NullPointerException.class, () -> builder.register(TestAction.OPEN, null, (a, b, c) -> PermissionDecision.allow()));
        assertThrows(NullPointerException.class, () -> builder.register(TestAction.OPEN, Box.class, null));
        assertThrows(NullPointerException.class, () -> PermissionRegistry.builder(null));
    }

    // --- helpers ---

    private PermissionRegistry allowingOpen() {
        return policy((actor, box, action) -> PermissionDecision.allow());
    }

    private PermissionRegistry policy(PermissionPolicy<Box> policy) {
        return PermissionRegistry.builder(logger).register(TestAction.OPEN, Box.class, policy).build();
    }

    private static void assertDenied(DenialReason reason, PermissionDecision decision) {
        PermissionDecision.Deny deny = switch (decision) {
            case PermissionDecision.Allow allow -> throw new AssertionError("expected a denial, got " + allow);
            case PermissionDecision.Deny d -> d;
        };
        assertEquals(reason, deny.reason());
    }

    private LogRecord onlyWarning() {
        synchronized (logs) {
            List<LogRecord> warnings = logs.stream().filter(r -> r.getLevel().equals(Level.WARNING)).toList();
            assertEquals(1, warnings.size(), "warnings: " + warnings.stream().map(LogRecord::getMessage).toList());
            return warnings.get(0);
        }
    }

    private long count(Level level) {
        synchronized (logs) {
            return logs.stream().filter(r -> r.getLevel().equals(level)).count();
        }
    }

    private boolean logged(Level level, String text) {
        synchronized (logs) {
            return logs.stream().anyMatch(r -> r.getLevel().equals(level) && r.getMessage().contains(text));
        }
    }

    enum TestAction implements PermissionAction {
        OPEN("test.open"),
        BREAK("test.break");

        private final String id;

        TestAction(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }
    }

    record IdAction(String id) implements PermissionAction {
    }

    record Box(String name) implements PermissionTarget {

        @Override
        public String describe() {
            return "box " + name;
        }
    }

    record Crate() implements PermissionTarget {

        @Override
        public String describe() {
            return "crate";
        }
    }
}
