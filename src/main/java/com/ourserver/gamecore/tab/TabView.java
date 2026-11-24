package com.ourserver.gamecore.tab;

import com.ourserver.gamecore.economy.Money;

import java.util.Objects;
import java.util.Optional;

/**
 * What one player's TAB footer shows: their own profile and the server as they see it.
 *
 * @param player     the viewer's name
 * @param balance    the viewer's wallet balance; empty while unknown, without a wallet, or after a failed read
 * @param claims     active claims the viewer owns
 * @param online     players online
 * @param maxPlayers the server's player limit
 * @param pingMillis the viewer's own latency
 * @param world      the label of the world the viewer is in ({@link TabLayout#worldLabel})
 */
record TabView(String player, Optional<Money> balance, int claims, int online, int maxPlayers, int pingMillis,
               String world) {

    TabView {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(balance, "balance");
        Objects.requireNonNull(world, "world");
    }
}
