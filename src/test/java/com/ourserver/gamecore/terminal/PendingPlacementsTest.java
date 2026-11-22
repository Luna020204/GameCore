package com.ourserver.gamecore.terminal;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Covers the stored form and the restart decision. Saving players and worlds needs a server. */
class PendingPlacementsTest {

    private static final UUID WORLD = UUID.fromString("7c1e0a52-3b9d-4f1a-8e2c-5d6f7a8b9c0d");

    private static PendingPlacements.Placement placement(int x) {
        return new PendingPlacements.Placement(UUID.randomUUID(), WORLD, x, 64, -12);
    }

    @Test
    void encodeThenDecodeKeepsEveryPlacementInOrder() {
        List<PendingPlacements.Placement> placements = List.of(placement(1), placement(-300), placement(0));
        List<String> bad = new ArrayList<>();
        assertEquals(placements, PendingPlacements.decode(PendingPlacements.encode(placements), bad::add));
        assertTrue(bad.isEmpty());
    }

    @Test
    void noPlacementsEncodeToNullSoTheKeyIsRemoved() {
        assertNull(PendingPlacements.encode(List.of()));
    }

    @Test
    void nothingStoredDecodesToNoPlacements() {
        assertTrue(PendingPlacements.decode(null, entry -> { throw new AssertionError(entry); }).isEmpty());
        assertTrue(PendingPlacements.decode("", entry -> { throw new AssertionError(entry); }).isEmpty());
    }

    @Test
    void unreadableEntriesAreReportedAndSkipped() {
        PendingPlacements.Placement good = placement(5);
        String stored = String.join("|",
                good.encode(),
                "2;" + UUID.randomUUID() + ";" + WORLD + ";1;2;3",
                "1;not-a-uuid;" + WORLD + ";1;2;3",
                "1;" + UUID.randomUUID() + ";" + WORLD + ";1;two;3",
                "1;" + UUID.randomUUID() + ";" + WORLD.toString().toUpperCase() + ";1;2;3",
                "1;" + UUID.randomUUID() + ";" + WORLD + ";1;2");
        List<String> bad = new ArrayList<>();
        assertEquals(List.of(good), PendingPlacements.decode(stored, bad::add));
        assertEquals(5, bad.size());
    }

    @Test
    void sameTerminalAtTheLocationMeansTheWorldWasSaved() {
        PendingPlacements.Placement p = placement(1);
        assertEquals(PendingPlacements.Resolution.ALREADY_PLACED, PendingPlacements.resolve(p, p.terminalId()));
    }

    @Test
    void noTerminalOrAnotherTerminalMeansRefund() {
        PendingPlacements.Placement p = placement(1);
        assertEquals(PendingPlacements.Resolution.REFUND, PendingPlacements.resolve(p, null));
        assertEquals(PendingPlacements.Resolution.REFUND, PendingPlacements.resolve(p, UUID.randomUUID()));
    }

    @Test
    void rejectsMissingIds() {
        assertThrows(NullPointerException.class, () -> new PendingPlacements.Placement(null, WORLD, 0, 0, 0));
        assertThrows(NullPointerException.class, () -> new PendingPlacements.Placement(UUID.randomUUID(), null, 0, 0, 0));
    }
}
