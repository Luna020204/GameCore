package com.ourserver.gamecore.terminal;

import org.bukkit.block.BlockFace;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * At most one model per placed terminal, and none for anything else, each with the neon screen its
 * terminal calls for. No Paper calls of its own: the world is reached through {@link Site} and time
 * through {@link Timer}. Main thread only.
 *
 * <ul>
 *   <li>Showing a terminal that already has a live model does nothing, so loading a chunk again or
 *       placing over it never makes a second one.</li>
 *   <li>A model whose terminal is gone (broken, replaced by a command) is removed by the next
 *       {@link #validate}; one whose display was removed (killed, its chunk unloaded) is made again.</li>
 *   <li>Unloading a chunk forgets its models and their timers; loading it shows them again, with the
 *       screen read from the terminal as it is then.</li>
 *   <li>The screen changes only when the state does: the neon display gets a new item, nothing is
 *       spawned. SOLD! has one timer per terminal; a second sale restarts it.</li>
 *   <li>Inventory changes are collected and the terminals re-read once, {@link #RECHECK_TICKS} later.</li>
 * </ul>
 */
final class TerminalModelRegistry {

    /** How long inventory changes (hoppers, players) are collected before the screens are re-read. */
    static final long RECHECK_TICKS = 10;

    /** A block position. */
    record Pos(UUID world, int x, int y, int z) {
        Pos {
            Objects.requireNonNull(world, "world");
        }

        int chunkX() {
            return x >> 4;
        }

        int chunkZ() {
            return z >> 4;
        }
    }

    /** A shown model: the display entities behind it. */
    interface Model {
        boolean isValid();

        void light(TerminalModel.Light light);

        /** Shows another neon screen on the existing display. */
        void neon(TerminalNeon.Display display);

        void remove();
    }

    /** What the registry needs of the world. */
    interface Site {
        boolean isLoaded(Pos pos);

        boolean isTerminal(Pos pos);

        BlockFace front(Pos pos);

        TerminalModel.Light light(Pos pos, BlockFace front);

        /** The terminal's stock and whether it could sell, read from the barrel. */
        TerminalNeon.Status status(Pos pos);

        Model spawn(Pos pos, BlockFace front, TerminalModel.Light light, TerminalNeon.Display neon);
    }

    /** Runs a task once, {@code ticks} later; the result cancels it. */
    interface Timer {
        Runnable after(long ticks, Runnable task);
    }

    private static final class Shown {
        private final Model model;
        private final BlockFace front;
        private TerminalModel.Light light;
        private TerminalNeon.Display neon;

        private Shown(Model model, BlockFace front, TerminalModel.Light light, TerminalNeon.Display neon) {
            this.model = model;
            this.front = front;
            this.light = light;
            this.neon = neon;
        }
    }

    private final Site site;
    private final Timer timer;
    private final Map<Pos, Shown> shown = new HashMap<>();
    private final Map<Pos, Runnable> soldTimers = new HashMap<>();
    private final Set<Pos> dirty = new LinkedHashSet<>();
    private boolean recheckQueued;

    TerminalModelRegistry(Site site, Timer timer) {
        this.site = Objects.requireNonNull(site, "site");
        this.timer = Objects.requireNonNull(timer, "timer");
    }

    /**
     * Draws the model on a terminal unless it already has a live one facing the same way.
     *
     * @return true if displays were spawned
     */
    boolean show(Pos pos) {
        if (!site.isLoaded(pos) || !site.isTerminal(pos)) {
            hide(pos);
            return false;
        }
        BlockFace front = site.front(pos);
        Shown current = shown.get(pos);
        if (current != null && current.model.isValid() && current.front == front) {
            return false;
        }
        if (current != null) {
            current.model.remove();
        }
        TerminalModel.Light light = site.light(pos, front);
        TerminalNeon.Display neon = screen(pos);
        shown.put(pos, new Shown(site.spawn(pos, front, light, neon), front, light, neon));
        return true;
    }

    /** Removes a terminal's model and its SOLD! timer, if it has them. */
    void hide(Pos pos) {
        cancelSold(pos);
        dirty.remove(pos);
        Shown removed = shown.remove(pos);
        if (removed != null) {
            removed.model.remove();
        }
    }

    void showAll(Collection<Pos> terminals) {
        terminals.forEach(this::show);
    }

    /** Forgets, and removes, every model in a chunk that is unloading. */
    void chunkUnloaded(UUID world, int chunkX, int chunkZ) {
        for (Pos pos : new ArrayList<>(shown.keySet())) {
            if (pos.world().equals(world) && pos.chunkX() == chunkX && pos.chunkZ() == chunkZ) {
                hide(pos);
            }
        }
    }

    /**
     * A sale was paid and committed: SOLD! for {@link TerminalNeon#SOLD_TICKS}, then the screen the
     * remaining stock calls for. Another sale in that time restarts the two seconds; it never adds a timer.
     */
    void sold(Pos pos) {
        if (!shown.containsKey(pos)) {
            return;
        }
        cancelSold(pos);
        soldTimers.put(pos, timer.after(TerminalNeon.SOLD_TICKS, () -> {
            soldTimers.remove(pos);
            refresh(pos);
        }));
        refresh(pos);
    }

    boolean isSold(Pos pos) {
        return soldTimers.containsKey(pos);
    }

    /** Re-reads a terminal and changes its screen if, and only if, its state changed. */
    void refresh(Pos pos) {
        Shown current = shown.get(pos);
        if (current == null || !current.model.isValid()) {
            return;
        }
        TerminalNeon.Display next = screen(pos);
        if (next != current.neon) {
            current.model.neon(next);
            current.neon = next;
        }
    }

    /** An inventory changed: re-read this terminal once, a few ticks from now, with any others that changed. */
    void changed(Pos pos) {
        if (!shown.containsKey(pos)) {
            return;
        }
        dirty.add(pos);
        if (!recheckQueued) {
            recheckQueued = true;
            timer.after(RECHECK_TICKS, this::recheck);
        }
    }

    /** Something every terminal depends on changed (a player joined or left): re-read them all soon. */
    void changedAll() {
        new ArrayList<>(shown.keySet()).forEach(this::changed);
    }

    private void recheck() {
        recheckQueued = false;
        List<Pos> due = new ArrayList<>(dirty);
        dirty.clear();
        due.forEach(this::refresh);
    }

    /**
     * The periodic check: a model in an unloaded chunk is forgotten, one whose terminal is gone is
     * removed, a lost display is made again, a changed light level is applied and the screen re-read
     * (a pause, an expired claim or the sales switch has no event of its own).
     */
    void validate() {
        for (Map.Entry<Pos, Shown> entry : new ArrayList<>(shown.entrySet())) {
            Pos pos = entry.getKey();
            Shown current = entry.getValue();
            if (!site.isLoaded(pos) || !site.isTerminal(pos)) {
                hide(pos);
            } else if (!current.model.isValid()) {
                show(pos);
            } else {
                TerminalModel.Light light = site.light(pos, current.front);
                if (!light.equals(current.light)) {
                    current.model.light(light);
                    current.light = light;
                }
                refresh(pos);
            }
        }
    }

    /** Removes every model and timer, for the plugin shutting down. */
    void clear() {
        new ArrayList<>(shown.keySet()).forEach(this::hide);
        dirty.clear();
    }

    boolean isShown(Pos pos) {
        return shown.containsKey(pos);
    }

    int size() {
        return shown.size();
    }

    TerminalNeon.Display neon(Pos pos) {
        Shown current = shown.get(pos);
        return current == null ? null : current.neon;
    }

    private TerminalNeon.Display screen(Pos pos) {
        return TerminalNeon.state(isSold(pos), site.status(pos)).display();
    }

    private void cancelSold(Pos pos) {
        Runnable cancel = soldTimers.remove(pos);
        if (cancel != null) {
            cancel.run();
        }
    }
}
