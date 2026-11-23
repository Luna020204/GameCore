package com.ourserver.gamecore.travel;

import java.util.function.Function;

/**
 * The square world border from {@code config.yml} ({@code world.border-size}), centred on the
 * overworld spawn. The nether gets one eighth of it, matching nether travel distances. Size 0 leaves
 * the borders as they are.
 *
 * @param size the side of the overworld border in blocks, or 0 for no change
 */
public record BorderSettings(int size) {

    public static final String SIZE_KEY = "world.border-size";
    static final int MIN_SIZE = 256;
    static final int MAX_SIZE = 59_999_968;

    public BorderSettings {
        if (size != 0 && (size < MIN_SIZE || size > MAX_SIZE)) {
            throw new IllegalArgumentException(SIZE_KEY + " must be 0 or between " + MIN_SIZE + " and " + MAX_SIZE
                    + ", got: " + size);
        }
    }

    public static BorderSettings parse(Function<String, Object> config) {
        Object value = config.apply(SIZE_KEY);
        if (value == null) {
            return new BorderSettings(0);
        }
        if (!(value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(SIZE_KEY + " must be a whole number, got: \"" + value + "\"");
        }
        long size = ((Number) value).longValue();
        if (size < 0 || size > MAX_SIZE) {
            throw new IllegalArgumentException(SIZE_KEY + " must be 0 or between " + MIN_SIZE + " and " + MAX_SIZE
                    + ", got: " + size);
        }
        return new BorderSettings((int) size);
    }

    public boolean enabled() {
        return size > 0;
    }

    /** The nether border: one eighth, but never under the smallest allowed size. */
    public int netherSize() {
        return Math.max(MIN_SIZE / 8, size / 8);
    }

    /**
     * Whether every block from {@code minX..maxX}, {@code minZ..maxZ} lies inside a square border of
     * {@code size} blocks centred on ({@code centerX}, {@code centerZ}).
     */
    public static boolean inside(double centerX, double centerZ, double size, int minX, int minZ, int maxX, int maxZ) {
        double half = size / 2;
        return minX >= centerX - half && maxX + 1 <= centerX + half
                && minZ >= centerZ - half && maxZ + 1 <= centerZ + half;
    }
}
