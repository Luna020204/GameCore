package com.ourserver.gamecore.economy;

import java.util.Objects;
import java.util.UUID;

/**
 * A player's wallet. Every player account has at most one.
 *
 * @param owner     the player's UUID
 * @param balance   the current balance
 * @param createdAt when the wallet was created, UTC epoch milliseconds
 * @param updatedAt when the balance last changed, UTC epoch milliseconds
 */
public record Wallet(UUID owner, Money balance, long createdAt, long updatedAt) {

    public Wallet {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(balance, "balance");
        if (updatedAt < createdAt) {
            throw new IllegalArgumentException("updatedAt " + updatedAt + " is before createdAt " + createdAt);
        }
    }
}
