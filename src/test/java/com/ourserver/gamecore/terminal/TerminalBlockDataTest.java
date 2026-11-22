package com.ourserver.gamecore.terminal;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Covers the stored form of a placed terminal. Writing it to a block needs a running server. */
class TerminalBlockDataTest {

    private static final UUID PLAYER = UUID.fromString("0b6f4c3e-2a41-4c4e-9a52-2f1d6a0c7e11");
    private static final UUID OTHER = UUID.fromString("5d2e8f10-7b3c-4a9d-8e61-0c4b2a9f3d27");

    private static TerminalBlockData.Decoded decode(Map<String, String> stored) {
        return TerminalBlockData.decode(stored::get);
    }

    @Test
    void placedByMakesThePlacerOwnerAndRecipient() {
        TerminalBlockData data = TerminalBlockData.placedBy(PLAYER, 1_000L);
        assertEquals(PLAYER, data.registeredOwner());
        assertEquals(PLAYER, data.payoutRecipient());
        assertEquals(1_000L, data.placedAt());
    }

    @Test
    void everyPlacementGetsItsOwnId() {
        assertNotEquals(TerminalBlockData.placedBy(PLAYER, 0).terminalId(),
                TerminalBlockData.placedBy(PLAYER, 0).terminalId());
    }

    @Test
    void encodeThenDecodeGivesTheSameData() {
        TerminalBlockData data = new TerminalBlockData(UUID.randomUUID(), PLAYER, OTHER, 42L);
        assertEquals(new TerminalBlockData.Decoded.Terminal(data), decode(data.encode()));
    }

    @Test
    void encodeWritesTheFormatVersion() {
        Map<String, String> stored = TerminalBlockData.placedBy(PLAYER, 0).encode();
        assertEquals("1", stored.get(TerminalBlockData.FORMAT));
        assertEquals(5, stored.size());
    }

    @Test
    void plainBarrelIsNotATerminal() {
        TerminalBlockData.Decoded decoded = decode(Map.of());
        assertInstanceOf(TerminalBlockData.Decoded.NotTerminal.class, decoded);
        assertFalse(decoded.isTerminal());
    }

    @Test
    void otherFieldsWithoutTheFormatAreNotATerminal() {
        Map<String, String> stored = new HashMap<>(TerminalBlockData.placedBy(PLAYER, 0).encode());
        stored.remove(TerminalBlockData.FORMAT);
        assertFalse(decode(stored).isTerminal());
    }

    @Test
    void unknownFormatIsCorruptButStillATerminal() {
        Map<String, String> stored = new HashMap<>(TerminalBlockData.placedBy(PLAYER, 0).encode());
        stored.put(TerminalBlockData.FORMAT, "2");
        TerminalBlockData.Decoded decoded = decode(stored);
        assertInstanceOf(TerminalBlockData.Decoded.Corrupt.class, decoded);
        assertTrue(decoded.isTerminal());
    }

    @Test
    void missingFieldIsCorrupt() {
        for (String field : new String[] {TerminalBlockData.TERMINAL_ID, TerminalBlockData.REGISTERED_OWNER,
                TerminalBlockData.PAYOUT_RECIPIENT, TerminalBlockData.PLACED_AT}) {
            Map<String, String> stored = new HashMap<>(TerminalBlockData.placedBy(PLAYER, 0).encode());
            stored.remove(field);
            assertInstanceOf(TerminalBlockData.Decoded.Corrupt.class, decode(stored), field);
        }
    }

    @Test
    void badValuesAreCorrupt() {
        Map<String, Map.Entry<String, String>> cases = Map.of(
                "not a uuid", Map.entry(TerminalBlockData.TERMINAL_ID, "terminal"),
                "short uuid", Map.entry(TerminalBlockData.REGISTERED_OWNER, "1-2-3-4-5"),
                "upper case uuid", Map.entry(TerminalBlockData.PAYOUT_RECIPIENT, PLAYER.toString().toUpperCase()),
                "not a number", Map.entry(TerminalBlockData.PLACED_AT, "soon"),
                "negative time", Map.entry(TerminalBlockData.PLACED_AT, "-1"));
        cases.forEach((name, change) -> {
            Map<String, String> stored = new HashMap<>(TerminalBlockData.placedBy(PLAYER, 0).encode());
            stored.put(change.getKey(), change.getValue());
            assertInstanceOf(TerminalBlockData.Decoded.Corrupt.class, decode(stored), name);
        });
    }

    @Test
    void rejectsNegativePlacedAt() {
        assertThrows(IllegalArgumentException.class, () -> new TerminalBlockData(UUID.randomUUID(), PLAYER, PLAYER, -1));
    }
}
