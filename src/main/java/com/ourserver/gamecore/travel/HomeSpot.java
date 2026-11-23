package com.ourserver.gamecore.travel;

import java.util.Optional;
import java.util.UUID;

/**
 * A saved home, stored in the player's data as {@code world;x;y;z;yaw;pitch}.
 */
record HomeSpot(UUID world, double x, double y, double z, float yaw, float pitch) {

    String encode() {
        return world + ";" + x + ";" + y + ";" + z + ";" + yaw + ";" + pitch;
    }

    /** The home in {@code text}, or empty when it is missing or damaged. */
    static Optional<HomeSpot> decode(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String[] parts = text.split(";", -1);
        if (parts.length != 6) {
            return Optional.empty();
        }
        try {
            HomeSpot spot = new HomeSpot(UUID.fromString(parts[0]), Double.parseDouble(parts[1]),
                    Double.parseDouble(parts[2]), Double.parseDouble(parts[3]), Float.parseFloat(parts[4]),
                    Float.parseFloat(parts[5]));
            return Double.isFinite(spot.x) && Double.isFinite(spot.y) && Double.isFinite(spot.z)
                    ? Optional.of(spot) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
