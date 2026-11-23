package com.ourserver.gamecore.claims;

import org.bukkit.entity.Player;

/**
 * Takes a player to a safe spot in one of their claims ({@code /claim tp}). The travel feature
 * supplies it, so the claim package does not need to know about cooldowns or safe spots.
 * Called on the main thread.
 */
@FunctionalInterface
public interface ClaimTeleporter {

    /**
     * {@code name} is how the claim is called in messages, such as "claim 2"; {@code arrived} runs on
     * the main thread once the player is there.
     */
    void teleport(Player player, ClaimArea area, String name, Runnable arrived);
}
