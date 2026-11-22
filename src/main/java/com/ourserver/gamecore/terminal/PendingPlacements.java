package com.ourserver.gamecore.terminal;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Terminal placements a player has made whose world side may not be on disk yet (GC-308, MS-85),
 * as plain data so it can be tested without a server.
 *
 * <p>Placing a terminal changes two things that the server saves to different files at different
 * times: the item leaves the player's inventory (player data) and a marked barrel appears (world
 * data). A crash between the two saves would lose the terminal or duplicate it. So a placement is
 * first written here, into the player's own PDC, and the player is saved: the missing item and
 * this record reach the disk together. Then the world is saved and the record is removed. If the
 * server dies in between, the record survives; at the next join, a record whose barrel is gone
 * means the world never saved the terminal, and the item is given back ({@link #resolve}).
 *
 * <p>Stored as one string: placements joined by {@code |}, each
 * {@code 1;terminalId;worldId;x;y;z}. The format is permanent once released.
 */
public final class PendingPlacements {

    /** The format version written at the start of each placement. */
    public static final String VERSION = "1";

    private static final String SEPARATOR = "|";
    private static final String FIELD_SEPARATOR = ";";

    private PendingPlacements() {
    }

    /** One placement waiting for the world to be saved. */
    public record Placement(UUID terminalId, UUID worldId, int x, int y, int z) {
        public Placement {
            Objects.requireNonNull(terminalId, "terminalId");
            Objects.requireNonNull(worldId, "worldId");
        }

        String encode() {
            return String.join(FIELD_SEPARATOR, VERSION, terminalId.toString(), worldId.toString(),
                    Integer.toString(x), Integer.toString(y), Integer.toString(z));
        }
    }

    /** What to do with a placement found after a restart. */
    public enum Resolution {
        /** The barrel with this terminal ID is there: the world was saved. Just drop the record. */
        ALREADY_PLACED,
        /** No barrel with this terminal ID: the world was not saved. Give the item back. */
        REFUND
    }

    /**
     * Decides a placement found after a restart.
     *
     * @param terminalIdAtLocation the terminal ID of the barrel now at the placement's location,
     *                             or {@code null} when there is no readable terminal there (or its
     *                             world no longer exists)
     */
    public static Resolution resolve(Placement placement, UUID terminalIdAtLocation) {
        Objects.requireNonNull(placement, "placement");
        return placement.terminalId().equals(terminalIdAtLocation) ? Resolution.ALREADY_PLACED : Resolution.REFUND;
    }

    /** The stored form of a list of placements; {@code null} for none, so the key can be removed. */
    public static String encode(List<Placement> placements) {
        Objects.requireNonNull(placements, "placements");
        if (placements.isEmpty()) {
            return null;
        }
        return String.join(SEPARATOR, placements.stream().map(Placement::encode).toList());
    }

    /**
     * Reads stored placements. Entries that cannot be read are reported through {@code bad} and
     * left out; an unreadable entry cannot be refunded safely, so it is logged for an admin.
     *
     * @param stored the stored string, or {@code null} for none
     */
    public static List<Placement> decode(String stored, java.util.function.Consumer<String> bad) {
        Objects.requireNonNull(bad, "bad");
        List<Placement> placements = new ArrayList<>();
        if (stored == null || stored.isEmpty()) {
            return placements;
        }
        for (String entry : stored.split("\\" + SEPARATOR, -1)) {
            String[] fields = entry.split(FIELD_SEPARATOR, -1);
            if (fields.length != 6 || !VERSION.equals(fields[0])) {
                bad.accept(entry);
                continue;
            }
            try {
                placements.add(new Placement(canonicalUuid(fields[1]), canonicalUuid(fields[2]),
                        Integer.parseInt(fields[3]), Integer.parseInt(fields[4]), Integer.parseInt(fields[5])));
            } catch (IllegalArgumentException e) {
                bad.accept(entry);
            }
        }
        return placements;
    }

    private static UUID canonicalUuid(String value) {
        UUID id = UUID.fromString(value);
        if (!id.toString().equals(value)) {
            throw new IllegalArgumentException("not a canonical UUID: " + value);
        }
        return id;
    }
}
