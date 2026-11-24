package com.ourserver.gamecore.tab;

import com.ourserver.gamecore.economy.Wallet;
import com.ourserver.gamecore.sidebar.SidebarSessions;
import net.kyori.adventure.text.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.ToIntFunction;

/**
 * Every shown TAB dashboard, one per online player, each with that player's own profile. No Paper calls
 * of its own: the player is reached through {@link Viewer}. Main thread only, except that a finished
 * balance read is handed to {@code mainThread} ({@link SidebarSessions}).
 *
 * <ul>
 *   <li>The balance comes from the wallet, read off the main thread, at most one read per player at a
 *       time; until a read succeeds, or after one fails, the footer shows {@code -}.</li>
 *   <li>A footer is sent only when it differs from the last one sent to that player.</li>
 *   <li>Nothing of a player is kept after {@link #close}.</li>
 * </ul>
 */
final class TabBoard {

    /** What the board needs of an online player. */
    interface Viewer {
        String name();

        int pingMillis();

        /** The label of the world they are in ({@link TabLayout#worldLabel}). */
        String world();

        void show(Component header, Component footer);
    }

    private final SidebarSessions balances;
    private final Function<UUID, Optional<Viewer>> viewers;
    private final ToIntFunction<UUID> claims;
    private final IntSupplier online;
    private final IntSupplier maxPlayers;
    // Main thread only. The footer last sent to each open player.
    private final Map<UUID, Component> shown = new HashMap<>();

    /**
     * @param lookup     reads a wallet without creating it ({@code WalletService.wallet})
     * @param mainThread runs a finished read on the main thread
     * @param failed     told of the first failed read of a session, for the log
     * @param viewers    an online player, empty once they are gone
     * @param claims     active claims a player owns now
     */
    TabBoard(Function<UUID, CompletableFuture<Optional<Wallet>>> lookup, Executor mainThread,
             BiConsumer<UUID, Throwable> failed, Function<UUID, Optional<Viewer>> viewers,
             ToIntFunction<UUID> claims, IntSupplier online, IntSupplier maxPlayers) {
        this.viewers = Objects.requireNonNull(viewers, "viewers");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.online = Objects.requireNonNull(online, "online");
        this.maxPlayers = Objects.requireNonNull(maxPlayers, "maxPlayers");
        this.balances = new SidebarSessions(lookup, mainThread, (player, balance) -> render(player), failed);
    }

    /** Shows the dashboard at once (balance {@code -} until read) and starts reading the balance. */
    void open(UUID player) {
        balances.open(player);
        shown.remove(player);
        if (render(player)) {
            balances.refresh(player);
        }
    }

    /** Forgets the player: nothing more is sent to them, and a read still running is dropped. */
    void close(UUID player) {
        balances.close(player);
        shown.remove(player);
    }

    boolean isOpen(UUID player) {
        return balances.isOpen(player);
    }

    Set<UUID> open() {
        return Set.copyOf(shown.keySet());
    }

    /** The timer: every open dashboard is drawn again and its balance read again. */
    void refreshAll() {
        for (UUID player : new ArrayList<>(shown.keySet())) {
            if (render(player)) {
                balances.refresh(player);
            }
        }
    }

    /** Draws every open dashboard again without reading balances, for example after someone joins or leaves. */
    void renderAll() {
        new ArrayList<>(shown.keySet()).forEach(this::render);
    }

    /**
     * Draws one player's dashboard, sending it only if it changed.
     *
     * @return false, and the player closed, when they are no longer online
     */
    boolean render(UUID player) {
        if (!balances.isOpen(player)) {
            return false;
        }
        Optional<Viewer> viewer = viewers.apply(player);
        if (viewer.isEmpty()) {
            close(player);
            return false;
        }
        Viewer target = viewer.get();
        Component footer = TabLayout.footer(new TabView(target.name(), balances.balance(player),
                claims.applyAsInt(player), online.getAsInt(), maxPlayers.getAsInt(), target.pingMillis(), target.world()));
        if (!footer.equals(shown.get(player))) {
            target.show(TabLayout.header(), footer);
            shown.put(player, footer);
        }
        return true;
    }
}
