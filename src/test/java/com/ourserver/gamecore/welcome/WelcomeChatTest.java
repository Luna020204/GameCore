package com.ourserver.gamecore.welcome;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Who gets the welcome on joining: only a player the world has never saved, as the server sees it in
 * {@link Player#hasPlayedBefore()}. The fake server below saves a player's data when they quit, like Paper.
 */
class WelcomeChatTest {

    private static final int LINES = WelcomeMessage.lines("SlabByte").size();
    private static final UUID NEWCOMER = UUID.randomUUID();
    private static final UUID VETERAN = UUID.randomUUID();

    /** Runs every scheduled step by hand; a step's cancel stops it. */
    private final List<Runnable> steps = new ArrayList<>();
    private final Set<Runnable> cancelled = new HashSet<>();
    private final List<Long> delays = new ArrayList<>();

    /** Players with saved data in the world, and who is online with what they were sent. */
    private final Set<UUID> saved = new HashSet<>(Set.of(VETERAN));
    private final Set<UUID> online = new HashSet<>();
    private final Map<UUID, List<String>> chats = new HashMap<>();

    private WelcomeChat welcome(boolean enabled) {
        WelcomeSessions sessions = new WelcomeSessions((delay, period, step) -> {
            steps.add(step);
            delays.add(delay);
            return () -> cancelled.add(step);
        }, id -> online.contains(id)
                ? Optional.of((Consumer<Component>) line -> chats.computeIfAbsent(id, key -> new ArrayList<>())
                        .add(PlainTextComponentSerializer.plainText().serialize(line)))
                : Optional.empty());
        return new WelcomeChat(new WelcomeSettings(enabled, 8, "SlabByte"), sessions);
    }

    private static Player player(UUID id, boolean playedBefore) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "hasPlayedBefore" -> playedBefore;
                    case "getName" -> "P" + id.toString().substring(0, 4);
                    case "hashCode" -> id.hashCode();
                    case "equals" -> proxy == args[0];
                    case "toString" -> "Player " + id;
                    default -> null;
                });
    }

    private void join(WelcomeChat welcome, UUID id) {
        online.add(id);
        welcome.onJoin(new PlayerJoinEvent(player(id, saved.contains(id)), Component.empty()));
    }

    private void quit(WelcomeChat welcome, UUID id) {
        welcome.onQuit(new PlayerQuitEvent(player(id, saved.contains(id)), Component.empty(),
                PlayerQuitEvent.QuitReason.DISCONNECTED));
        online.remove(id);
        saved.add(id); // Paper writes the player's data when they leave
    }

    /** One line interval passing for every running welcome. */
    private void tick(int times) {
        for (int i = 0; i < times; i++) {
            for (Runnable step : List.copyOf(steps)) {
                if (!cancelled.contains(step)) {
                    step.run();
                }
            }
        }
    }

    private int live() {
        return (int) steps.stream().filter(step -> !cancelled.contains(step)).count();
    }

    @Test
    void aNewPlayersFirstJoinPlaysTheWelcome() {
        WelcomeChat welcome = welcome(true);

        join(welcome, NEWCOMER);
        tick(LINES + 2);

        assertEquals(LINES, chats.get(NEWCOMER).size(), "each line once");
        assertEquals("  WELCOME TO SLABBYTE", chats.get(NEWCOMER).get(1));
        assertEquals(List.of(WelcomeChat.START_DELAY_TICKS), delays);
        assertEquals(0, live());
    }

    @Test
    void aPlayerWhoPlayedBeforeGetsNoWelcome() {
        WelcomeChat welcome = welcome(true);

        join(welcome, VETERAN);
        tick(LINES + 2);

        assertFalse(chats.containsKey(VETERAN));
        assertTrue(steps.isEmpty(), "nothing is even scheduled");
    }

    @Test
    void aNewPlayerRejoiningGetsNoSecondWelcome() {
        WelcomeChat welcome = welcome(true);
        join(welcome, NEWCOMER);
        tick(LINES);
        quit(welcome, NEWCOMER);

        join(welcome, NEWCOMER);
        tick(LINES + 2);

        assertEquals(LINES, chats.get(NEWCOMER).size(), "still only the first welcome");
        assertEquals(1, steps.size());
    }

    @Test
    void leavingDuringTheWelcomeStopsItAndTheNextJoinIsNotAFirstJoin() {
        WelcomeChat welcome = welcome(true);
        join(welcome, NEWCOMER);
        tick(2);

        quit(welcome, NEWCOMER);
        assertEquals(0, live(), "the task is cancelled on quit");
        tick(LINES);
        assertEquals(2, chats.get(NEWCOMER).size(), "nothing after quitting");

        join(welcome, NEWCOMER);
        tick(LINES + 2);
        assertEquals(2, chats.get(NEWCOMER).size(), "not treated as new again");
        assertEquals(1, steps.size());
    }

    @Test
    void anyOperatorCanReplayItWithGcwelcomeWhateverTheirHistory() {
        WelcomeChat welcome = welcome(true);
        join(welcome, VETERAN);

        welcome.preview(VETERAN);
        tick(LINES + 2);

        assertEquals(LINES, chats.get(VETERAN).size());
        assertEquals(List.of(0L), delays, "a preview starts at once");
        assertFalse(chats.containsKey(NEWCOMER), "nobody else sees it");
    }

    @Test
    void turnedOffNobodyGetsItOnJoinButThePreviewStillWorks() {
        WelcomeChat welcome = welcome(false);

        join(welcome, NEWCOMER);
        tick(LINES + 2);
        assertFalse(chats.containsKey(NEWCOMER));
        assertTrue(steps.isEmpty());

        welcome.preview(NEWCOMER);
        tick(LINES);
        assertEquals(LINES, chats.get(NEWCOMER).size());
    }

    @Test
    void stopAllCancelsAWelcomeInProgress() {
        WelcomeChat welcome = welcome(true);
        join(welcome, NEWCOMER);
        tick(1);

        welcome.stopAll();
        tick(LINES);

        assertEquals(1, chats.get(NEWCOMER).size());
        assertEquals(0, live());
    }
}
