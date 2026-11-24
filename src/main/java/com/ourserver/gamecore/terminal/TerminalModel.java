package com.ourserver.gamecore.terminal;

import org.bukkit.block.BlockFace;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

/**
 * The SlabByte Sell Terminal MK-I model drawn over a placed terminal: which way it faces, how the
 * display entity turns it, and how bright it is. No Paper calls; the shapes and textures are in the
 * {@code slabbyte} resource pack ({@code resourcepacks/slabbyte}).
 *
 * <p>The terminal stays a barrel: hoppers, its 27 slots, collision, clicks, breaking and its data
 * are the barrel's, unchanged. The model is an item display at the barrel's centre showing a barrel
 * item whose {@code custom_model_data} string is {@link #MODEL_KEY}. The pack draws that item as the
 * machine; without the pack the client draws a plain barrel, so a player without it sees the terminal
 * as before.
 */
final class TerminalModel {

    /** The {@code custom_model_data} string the pack's {@code minecraft:barrel} item definition selects on. */
    static final String MODEL_KEY = "slabbyte:sell_terminal_mk1";

    /**
     * The neon layer: only the SELL letters and the status LED, drawn by a second display at full
     * brightness. A model drawn as an item gets one light level for all of it (the 26.3 client ignores
     * {@code light_emission} there), so a separate display is the only way to light just the letters.
     */
    static final String NEON_KEY = "slabbyte:sell_terminal_mk1_neon";

    /** The neon layer's fixed brightness: full block light, so it looks the same by day and by night. */
    static final Light NEON_LIGHT = new Light(15, 15);

    /**
     * Whether a player sees the neon layer: only with the server's resource pack loaded. Without it the
     * layer would be drawn as a fully lit plain barrel, so it is hidden from them.
     */
    static boolean showsNeon(org.bukkit.event.player.PlayerResourcePackStatusEvent.Status status) {
        return status == org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED;
    }

    /**
     * Whether a joining player sees the neon layer. Their stored status is their last answer to any pack,
     * so it only counts when the server sends a resource pack of its own: that pack is answered while
     * joining, before anything else can send one. Without a server pack nobody sees it.
     */
    static boolean seesNeonOnJoin(java.util.Optional<java.util.UUID> serverPack,
                                  org.bukkit.event.player.PlayerResourcePackStatusEvent.Status lastStatus) {
        return serverPack.isPresent() && showsNeon(lastStatus);
    }

    /** What a pack answer during play does to a player's neon layer. */
    enum NeonAnswer { SHOW, HIDE, IGNORE }

    /**
     * Only answers about the server's own pack count: another plugin's pack loading (or failing) says
     * nothing about whether the player has the terminal models.
     */
    static NeonAnswer neonAnswer(java.util.Optional<java.util.UUID> serverPack, java.util.UUID answeredPack,
                                 org.bukkit.event.player.PlayerResourcePackStatusEvent.Status status) {
        if (serverPack.isEmpty() || !serverPack.get().equals(answeredPack)) {
            return NeonAnswer.IGNORE;
        }
        if (showsNeon(status)) {
            return NeonAnswer.SHOW;
        }
        return hidesNeon(status) ? NeonAnswer.HIDE : NeonAnswer.IGNORE;
    }

    /** A final answer that means the player does not have the pack (any more). */
    static boolean hidesNeon(org.bukkit.event.player.PlayerResourcePackStatusEvent.Status status) {
        return switch (status) {
            case DECLINED, FAILED_DOWNLOAD, INVALID_URL, FAILED_RELOAD, DISCARDED -> true;
            default -> false;
        };
    }

    /** Scoreboard tag of every model display, so leftovers can be found and removed. */
    static final String TAG = "slabbyte_terminal_model";

    /**
     * A little over a block, so the model's faces sit just outside the barrel's and never flicker
     * against them; without the pack the plain barrel drawn here covers the real one the same way.
     */
    static final float SCALE = 1.004f;

    /** The front of an existing terminal that has no stored front and a barrel facing up or down. */
    static final BlockFace DEFAULT_FRONT = BlockFace.SOUTH;

    private static final List<BlockFace> HORIZONTAL = List.of(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST);

    private TerminalModel() {
    }

    static boolean isHorizontal(BlockFace face) {
        return HORIZONTAL.contains(face);
    }

    /** The front of a terminal a player places: towards the player, like a furnace. */
    static BlockFace placedFront(BlockFace playerFacing) {
        BlockFace towardsPlayer = playerFacing.getOppositeFace();
        return isHorizontal(towardsPlayer) ? towardsPlayer : DEFAULT_FRONT;
    }

    /**
     * Which way the machine's front faces: the stored front of a terminal placed since the model
     * existed; otherwise the barrel's own facing when it is horizontal (a barrel faces the player who
     * placed it); otherwise {@link #DEFAULT_FRONT}. Older terminals are never written to for this.
     */
    static BlockFace front(Optional<String> stored, BlockFace barrelFacing) {
        Optional<BlockFace> saved = stored.flatMap(TerminalModel::parseFront);
        if (saved.isPresent()) {
            return saved.get();
        }
        return isHorizontal(barrelFacing) ? barrelFacing : DEFAULT_FRONT;
    }

    static Optional<BlockFace> parseFront(String text) {
        try {
            BlockFace face = BlockFace.valueOf(text.trim().toUpperCase(Locale.ROOT));
            return isHorizontal(face) ? Optional.of(face) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * The display's transformation for a model whose front is its south (+Z) side. The display keeps
     * yaw 0: the client turns a display by {@code 180° - yaw} and an item display by another 180°, so
     * at yaw 0 the only turn left is this one.
     */
    static Transformation transformation(BlockFace front) {
        return new Transformation(new Vector3f(), rotation(front), new Vector3f(SCALE, SCALE, SCALE), new Quaternionf());
    }

    /** The turn about +Y that takes the model's south side (+Z) to {@code front}. */
    static Quaternionf rotation(BlockFace front) {
        double angle = switch (front) {
            case SOUTH -> 0;
            case EAST -> Math.PI / 2;
            case NORTH -> Math.PI;
            case WEST -> -Math.PI / 2;
            default -> throw new IllegalArgumentException("A terminal faces north, east, south or west, not " + front);
        };
        return new Quaternionf().rotationY((float) angle);
    }

    /** Light at a block next to the terminal. */
    record Neighbour(boolean occluding, int blockLight, int skyLight) {
    }

    /** The brightness the model is drawn with. */
    record Light(int block, int sky) {
        Light {
            if (block < 0 || block > 15 || sky < 0 || sky > 15) {
                throw new IllegalArgumentException("Light levels are 0-15: " + block + ", " + sky);
            }
        }
    }

    /**
     * The model's light: the brightest open block next to the terminal. The inside of a barrel is
     * always dark, so the display cannot use the light where it stands. Sky light is the level, not
     * the time of day: the client still darkens it at night.
     */
    static Light light(List<Neighbour> neighbours) {
        int block = 0;
        int sky = 0;
        for (Neighbour neighbour : neighbours) {
            if (!neighbour.occluding()) {
                block = Math.max(block, neighbour.blockLight());
                sky = Math.max(sky, neighbour.skyLight());
            }
        }
        return new Light(block, sky);
    }

    /** The sides whose light counts, front first. */
    static List<BlockFace> lightSides(BlockFace front) {
        return List.of(front, BlockFace.UP, BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST, BlockFace.DOWN);
    }

    /** {@code terminal-model.enabled}: draw the model over terminals; false leaves them plain barrels. */
    static boolean enabled(Function<String, Object> config) {
        Object value = config.apply(ENABLED_KEY);
        if (value == null) {
            return true;
        }
        if (!(value instanceof Boolean flag)) {
            throw new IllegalArgumentException(ENABLED_KEY + " must be true or false, got: \"" + value + "\"");
        }
        return flag;
    }

    static final String ENABLED_KEY = "terminal-model.enabled";
}
