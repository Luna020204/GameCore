package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.claims.ActiveClaim;
import com.ourserver.gamecore.claims.ClaimRole;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * The rules of Crafter Compression Mode (GC-301). No Paper calls, so each rule is tested without a
 * server; {@link CrafterCompressionListener} and {@link CrafterCommand} apply them to real blocks.
 *
 * <p>A Crafter in Compression Mode is a dedicated compressor: it never crafts the vanilla way. It
 * crafts one Condensed Bone Meal when all nine slots hold exactly 64 plain bone meal (576), and until
 * then every craft it attempts is cancelled, so nothing is used up and no bone block comes out. A
 * Crafter without the mode is not touched at all.
 */
final class CrafterCompression {

    /** {@code compression.crafter.enabled}: off unless a server turns it on. */
    static final String ENABLED_KEY = "compression.crafter.enabled";

    private CrafterCompression() {
    }

    /** Whether the feature is on. A missing value is false; anything but true or false is an error. */
    static boolean enabled(Function<String, Object> config) {
        Object value = config.apply(ENABLED_KEY);
        if (value == null) {
            return false;
        }
        if (!(value instanceof Boolean flag)) {
            throw new IllegalArgumentException(ENABLED_KEY + " must be true or false, got: \"" + value + "\"");
        }
        return flag;
    }

    /** What happens to a craft a Crafter attempts. */
    enum Decision {
        /** No Compression Mode: vanilla crafts as usual, GameCore does not touch the event. */
        VANILLA,
        /** Compression Mode, but not ready: the craft is cancelled and nothing changes. */
        WAIT,
        /** Compression Mode with a full 576 grid: the craft is cancelled and GameCore crafts next tick. */
        COMPRESS
    }

    /**
     * @param modeStored   the Crafter carries the mode, valid or not
     * @param claimApplies the claim the mode was turned on in is still active over the Crafter
     * @param pending      an earlier craft was not confirmed (see {@link CrafterCompressionCraft})
     */
    static Decision decide(boolean modeStored, boolean claimApplies, boolean pending, CondensedRecipe.Match match) {
        Objects.requireNonNull(match, "match");
        if (!modeStored) {
            return Decision.VANILLA;
        }
        return claimApplies && !pending && match.matched() ? Decision.COMPRESS : Decision.WAIT;
    }

    /**
     * The mode belongs to the claim it was turned on in. When that claim expires, or another claim
     * now covers the Crafter, it stops compressing (and keeps waiting) until the new owner turns it
     * on again.
     */
    static boolean claimApplies(Optional<UUID> boundClaim, Optional<UUID> activeClaimHere) {
        return boundClaim.isPresent() && boundClaim.equals(activeClaimHere);
    }

    /** The claim ID stored as the mode, or empty for a damaged value. */
    static Optional<UUID> parseClaim(String stored) {
        if (stored == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(stored.trim()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * Who may switch the mode or look at it: the claim's Owner or a Manager, or a server admin.
     * Members, visitors and players outside any claim may not.
     */
    static boolean mayUse(Optional<ClaimRole> roleHere, boolean admin) {
        return admin || roleHere.filter(role -> role == ClaimRole.OWNER || role == ClaimRole.MANAGER).isPresent();
    }

    /** {@link #mayUse} for a player, with their role from the claim over the Crafter ({@link ActiveClaim#roleOf}). */
    static boolean mayUse(Optional<ActiveClaim> claimHere, UUID player, boolean admin) {
        Objects.requireNonNull(player, "player");
        return mayUse(claimHere.map(active -> active.roleOf(player)), admin);
    }

    /**
     * The side a Crafter puts its result out of: the first half of its orientation
     * ({@code NORTH_UP} faces north, {@code DOWN_EAST} faces down).
     */
    static BlockFace front(String orientation) {
        String name = orientation.toUpperCase(Locale.ROOT);
        int split = name.indexOf('_');
        if (split <= 0) {
            throw new IllegalArgumentException("Not a crafter orientation: " + orientation);
        }
        BlockFace face = BlockFace.valueOf(name.substring(0, split));
        return switch (face) {
            case NORTH, EAST, SOUTH, WEST, UP, DOWN -> face;
            default -> throw new IllegalArgumentException("Not a crafter orientation: " + orientation);
        };
    }

    /** Plain bone meal in the grid, counted towards the 576. Custom items never count. */
    static int rawTotal(CondensedRecipe recipe, List<MatrixSlot> slots) {
        Material raw = recipe.variant().resource().rawMaterial();
        int total = 0;
        for (MatrixSlot slot : slots) {
            if (!slot.isEmpty() && !slot.custom() && slot.material() == raw) {
                total += slot.amount();
            }
        }
        return total;
    }

    /** The grid as three rows of plain bone meal counts, such as {@code 64 64 64 / 64 12 0 / 0 0 0}. */
    static String gridRows(CondensedRecipe recipe, List<MatrixSlot> slots) {
        Material raw = recipe.variant().resource().rawMaterial();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < slots.size(); i++) {
            if (i > 0) {
                text.append(i % 3 == 0 ? " / " : " ");
            }
            MatrixSlot slot = slots.get(i);
            boolean counts = !slot.isEmpty() && !slot.custom() && slot.material() == raw;
            text.append(counts ? Integer.toString(slot.amount()) : slot.isEmpty() ? "0" : "x");
        }
        return text.toString();
    }

    /**
     * The marker a Crafter carries while a craft is in progress: written in the same block update
     * that empties its grid, removed once the result is confirmed in the output or the grid is put
     * back. A Crafter found with it after a crash, or after a delivery GameCore could not confirm,
     * holds the details an admin needs to check the output by hand.
     */
    static String pendingRecord(UUID craftId, long at, String output, int outputBefore) {
        return pendingRecordText(craftId, at, output, outputBefore);
    }

    /**
     * Normal mode changes ({@code on}, {@code off}) are refused while a craft is unconfirmed: they would
     * hide it. Only an admin's {@code resolve} clears it, after checking the output.
     */
    static boolean mayChangeMode(boolean pending) {
        return !pending;
    }

    /** What an admin found when checking the output of an unconfirmed craft. */
    enum Resolution {
        /** The Condensed Bone Meal is there: only the marker goes. */
        DELIVERED,
        /** It is not: the 576 bone meal go back into the (empty) grid with the marker. */
        REFUND;

        static Optional<Resolution> parse(String text) {
            return switch (text.toLowerCase(Locale.ROOT)) {
                case "delivered" -> Optional.of(DELIVERED);
                case "refund" -> Optional.of(REFUND);
                default -> Optional.empty();
            };
        }
    }

    /** The craft ID in a pending marker, or empty for a damaged one. */
    static Optional<UUID> pendingCraftId(String record) {
        if (record == null) {
            return Optional.empty();
        }
        for (String part : record.split(";")) {
            if (part.startsWith("craft=")) {
                return parseClaim(part.substring("craft=".length()));
            }
        }
        return Optional.empty();
    }

    /** The short ID shown to admins and typed back to resolve: the first 8 characters. */
    static String shortCraftId(String record) {
        return pendingCraftId(record).map(id -> id.toString().substring(0, 8)).orElse("damaged");
    }

    /**
     * Whether the ID an admin typed names this marker's craft: at least its first 8 characters. A
     * damaged marker is matched by the word {@code damaged}. This makes the admin look at the status
     * first, and keeps a resolve meant for one Crafter from clearing another.
     */
    static boolean sameCraft(String record, String typed) {
        String given = typed.trim().toLowerCase(Locale.ROOT);
        Optional<UUID> id = pendingCraftId(record);
        if (id.isEmpty()) {
            return record != null && given.equals("damaged");
        }
        return given.length() >= 8 && id.get().toString().startsWith(given);
    }

    private static String pendingRecordText(UUID craftId, long at, String output, int outputBefore) {
        return "craft=" + craftId + ";at=" + at + ";output=" + output + ";before=" + outputBefore
                + ";input=" + CondensedRecipe.CONDENSED_BONE_MEAL.variant().tier().inputAmount();
    }
}
