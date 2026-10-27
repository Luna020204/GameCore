package com.ourserver.gamecore.identity;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;

import java.util.Objects;

/**
 * Records every allowed login before the player enters the world, and refuses the login if the
 * account cannot be recorded.
 *
 * <p>It runs at {@link EventPriority#HIGHEST} so most other plugins have already decided; a login
 * they refused is left alone and gets no account. It only ever refuses, never allows. A plugin
 * listening later (at {@code MONITOR}, which should not change the result) or a later server check
 * such as the whitelist or a ban can still refuse a player who already has an account recorded.
 */
public final class PlayerLoginListener implements Listener {

    private final PlayerLoginHandler handler;

    public PlayerLoginListener(PlayerLoginHandler handler) {
        this.handler = Objects.requireNonNull(handler, "handler");
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onAsyncPreLogin(AsyncPlayerPreLoginEvent event) {
        handler.admit(event.getLoginResult(), event.getUniqueId(), event.getName())
                .ifPresent(message -> event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, message));
    }
}
