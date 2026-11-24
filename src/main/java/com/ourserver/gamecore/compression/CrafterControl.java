package com.ourserver.gamecore.compression;

import org.bukkit.event.inventory.ClickType;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The rules of the Crafter Control menu (GC-301): when a right-click opens it, what its buttons do,
 * and what its status shows. No Paper calls, so they are tested without a server;
 * {@link CrafterControlListener} and {@link CrafterControlActions} apply them.
 *
 * <p>The menu is 27 slots: {@value #TOGGLE_SLOT} switches Compression Mode, {@value #STATUS_SLOT}
 * shows the status, {@value #OPEN_SLOT} opens the Crafter's own 3x3 window. Every click and drag
 * while it is open is cancelled; only a plain left or right click on a button does anything.
 */
final class CrafterControl {

    static final String TITLE = "Crafter Control";
    static final int SIZE = 27;
    static final int TOGGLE_SLOT = 11;
    static final int STATUS_SLOT = 13;
    static final int OPEN_SLOT = 15;
    /** How far from the Crafter's centre a player may use the menu, in blocks. */
    static final double REACH = 6.0;

    private CrafterControl() {
    }

    // --- opening

    /** What a click on a block does. */
    enum Route {
        /** Open the Crafter Control menu instead of the Crafter. */
        MENU,
        /** The off-hand half of a click that opened the menu: nothing else may happen. */
        SWALLOW,
        /** Not ours: vanilla, or another plugin, decides. */
        VANILLA
    }

    /**
     * A plain right-click on a Crafter opens the menu. Vanilla opens a Crafter on any non-sneaking
     * right-click, whatever is held, so the off-hand half of that click must not place or use
     * anything either. Sneaking keeps vanilla (place a block against it, or open it bare-handed), and
     * a click claim protection already refused stays refused.
     */
    static Route route(boolean rightClickBlock, boolean crafter, boolean sneaking, boolean mainHand, boolean blockUseDenied) {
        if (!rightClickBlock || !crafter || sneaking || blockUseDenied) {
            return Route.VANILLA;
        }
        return mainHand ? Route.MENU : Route.SWALLOW;
    }

    // --- clicks

    enum Button {
        TOGGLE,
        OPEN,
        NONE
    }

    /**
     * Which button a click presses. Only a plain left or right click in the menu's own slots; shift
     * clicks, number keys, double clicks, drops and the player's inventory press nothing.
     */
    static Button button(int rawSlot, ClickType click) {
        if (rawSlot < 0 || rawSlot >= SIZE || (click != ClickType.LEFT && click != ClickType.RIGHT)) {
            return Button.NONE;
        }
        return switch (rawSlot) {
            case TOGGLE_SLOT -> Button.TOGGLE;
            case OPEN_SLOT -> Button.OPEN;
            default -> Button.NONE;
        };
    }

    // --- the mode switch

    enum Toggle {
        TURN_ON,
        TURN_OFF,
        /** Not the claim's Owner or a Manager, and not an admin. */
        DENIED,
        /** An unconfirmed craft: only an admin's resolve unlocks it. */
        PENDING,
        /** Turning on needs an active claim over the Crafter. */
        NO_CLAIM
    }

    /** Read from the block and the claim at the moment of the click, never from the menu. */
    static Toggle toggle(boolean mayChange, boolean pending, boolean claimHere, boolean modeStored) {
        if (!mayChange) {
            return Toggle.DENIED;
        }
        if (!CrafterCompression.mayChangeMode(pending)) {
            return Toggle.PENDING;
        }
        if (modeStored) {
            return Toggle.TURN_OFF;
        }
        return claimHere ? Toggle.TURN_ON : Toggle.NO_CLAIM;
    }

    // --- the status

    /** Where the Crafter's result would go right now. */
    enum OutputState {
        ROOM,
        FULL,
        BLOCKED
    }

    /** Everything the status shows, read fresh from the block, the claim and the player. */
    record Snapshot(boolean modeStored, boolean claimHere, boolean claimApplies, boolean pending, String pendingId,
                    int boneMeal, int needed, boolean gridReady, OutputState output, String outputText,
                    boolean mayChange) {

        Snapshot {
            Objects.requireNonNull(output, "output");
            Objects.requireNonNull(outputText, "outputText");
        }
    }

    enum Readiness {
        MODE_OFF,
        PENDING,
        CLAIM_PAUSED,
        NEEDS_BONE_MEAL,
        OUTPUT_FULL,
        OUTPUT_BLOCKED,
        READY
    }

    /** The first thing that keeps the next redstone pulse from compressing, or READY. */
    static Readiness readiness(Snapshot s) {
        if (!s.modeStored()) {
            return Readiness.MODE_OFF;
        }
        if (s.pending()) {
            return Readiness.PENDING;
        }
        if (!s.claimApplies()) {
            return Readiness.CLAIM_PAUSED;
        }
        if (!s.gridReady()) {
            return Readiness.NEEDS_BONE_MEAL;
        }
        return switch (s.output()) {
            case ROOM -> Readiness.READY;
            case FULL -> Readiness.OUTPUT_FULL;
            case BLOCKED -> Readiness.OUTPUT_BLOCKED;
        };
    }

    /** The toggle button's label. */
    static String toggleName(Snapshot s) {
        return s.modeStored() ? "Compression: ON" : "Compression: OFF";
    }

    /** The toggle button's lore. */
    static List<String> toggleLore(Snapshot s) {
        List<String> lines = new ArrayList<>();
        lines.add(s.modeStored()
                ? "This Crafter only makes Condensed Bone Meal."
                : "This Crafter crafts vanilla recipes.");
        if (s.pending()) {
            lines.add("Locked: an unconfirmed craft needs an admin.");
        } else if (!s.mayChange()) {
            lines.add("Only the claim owner, a manager or an admin");
            lines.add("can change this.");
        } else if (!s.modeStored() && !s.claimHere()) {
            lines.add("Needs an active claim to turn on.");
        } else {
            lines.add(s.modeStored() ? "Click to turn off." : "Click to turn on.");
        }
        return lines;
    }

    /** The status item's lore, in English. */
    static List<String> statusLore(Snapshot s) {
        List<String> lines = new ArrayList<>();
        lines.add("Mode: " + (s.modeStored() ? "ON" : "OFF"));
        lines.add("Bone Meal: " + s.boneMeal() + " / " + s.needed());
        lines.add("Ready: " + readinessText(readiness(s)));
        lines.add("Claim: " + claimText(s));
        lines.add("Output: " + s.outputText());
        if (s.pending()) {
            lines.add("WARNING: unconfirmed craft " + s.pendingId() + ".");
            lines.add("An admin must check the output and run");
            lines.add("/crafter compress resolve " + s.pendingId() + " delivered|refund");
        }
        return lines;
    }

    static String readinessText(Readiness readiness) {
        return switch (readiness) {
            case MODE_OFF -> "No (Compression Mode is off)";
            case PENDING -> "No (stopped: unconfirmed craft)";
            case CLAIM_PAUSED -> "No (paused: claim not active)";
            case NEEDS_BONE_MEAL -> "No (needs 9 stacks of 64 Bone Meal)";
            case OUTPUT_FULL -> "No (output is full)";
            case OUTPUT_BLOCKED -> "No (output cannot take it)";
            case READY -> "Yes (next redstone pulse)";
        };
    }

    static String claimText(Snapshot s) {
        if (!s.claimHere()) {
            return s.modeStored() ? "None here (mode paused)" : "None here";
        }
        if (s.modeStored() && !s.claimApplies()) {
            return "Different claim (mode paused)";
        }
        return "Active";
    }
}
