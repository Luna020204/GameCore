package com.ourserver.gamecore.identity;

import com.destroystokyo.paper.profile.PlayerProfile;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Records every login that passed the server's first access checks, before the player enters the
 * world, and disconnects the player if the account cannot be recorded.
 *
 * <p>It listens to the configuration phase, not to {@link AsyncPlayerPreLoginEvent}: by now the
 * server has checked bans, the whitelist and the player limit, and login listeners of other plugins
 * have had their say, so a player they refused gets no account. The event is asynchronous and the
 * connection waits for it to end, so waiting for the database here does not stop the server tick.
 *
 * <p>The event cannot be cancelled and the server continues the connection whatever a listener
 * throws, so every failure here must end in a disconnect. A later step can still end the connection
 * after the account was stored: the server checks access once more when configuration finishes, and
 * the player can simply leave. See docs/identity.md.
 */
public final class PlayerLoginListener implements Listener {

    private final PlayerLoginHandler handler;

    public PlayerLoginListener(PlayerLoginHandler handler) {
        this.handler = Objects.requireNonNull(handler, "handler");
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onConnectionConfigure(AsyncPlayerConnectionConfigureEvent event) {
        PlayerConfigurationConnection connection = event.getConnection();
        Optional<Component> refusal;
        try {
            if (!connection.isConnected()) {
                return;
            }
            PlayerProfile profile = connection.getProfile();
            UUID id = profile.getId();
            String name = profile.getName();
            if (id == null || name == null) {
                throw new IllegalStateException("The connection's profile has no " + (id == null ? "id" : "name"));
            }
            // Reaching this event means the server let the login through so far; the handler only
            // takes the older event's result type to tell that.
            refusal = handler.admit(AsyncPlayerPreLoginEvent.Result.ALLOWED, id, name);
        } catch (RuntimeException | Error e) {
            // Thrown on after the disconnect so that the server logs it.
            try {
                disconnectIfConnected(connection, PlayerLoginHandler.REFUSED);
            } catch (RuntimeException | Error disconnectFailure) {
                e.addSuppressed(disconnectFailure);
            }
            throw e;
        }
        refusal.ifPresent(message -> disconnectIfConnected(connection, message));
    }

    private static void disconnectIfConnected(PlayerConfigurationConnection connection, Component message) {
        if (connection.isConnected()) {
            connection.disconnect(message);
        }
    }
}
