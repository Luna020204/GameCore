package com.ourserver.gamecore.identity.permission;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PermissionContextTest {

    private static final PermissionTarget TARGET = () -> "target";

    @Test
    void holdsTheActorAndTarget() {
        UUID actor = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

        PermissionContext context = new PermissionContext(actor, TARGET);

        assertEquals(actor, context.actorId());
        assertEquals(TARGET, context.target());
    }

    @Test
    void anyUuidIsAnActorIncludingTheNilUuid() {
        assertEquals(new UUID(0, 0), new PermissionContext(new UUID(0, 0), TARGET).actorId());
    }

    @Test
    void actorAndTargetAreRequired() {
        assertThrows(NullPointerException.class, () -> new PermissionContext(null, TARGET));
        assertThrows(NullPointerException.class, () -> new PermissionContext(UUID.randomUUID(), null));
    }
}
