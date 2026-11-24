package com.ourserver.gamecore.tab;

import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.Wallet;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Each player's own dashboard, kept up to date, and nothing sent that did not change. */
class TabBoardTest {

    private static final UUID BYEOLAN = UUID.randomUUID();
    private static final UUID LUNA = UUID.randomUUID();

    /** An online player the board can reach; records what it was sent. */
    private static final class FakeViewer implements TabBoard.Viewer {
        final String name;
        int ping = 32;
        String world = "Survival";
        final List<String> footers = new ArrayList<>();
        final List<String> headers = new ArrayList<>();

        FakeViewer(String name) {
            this.name = name;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public int pingMillis() {
            return ping;
        }

        @Override
        public String world() {
            return world;
        }

        @Override
        public void show(Component header, Component footer) {
            headers.add(plain(header));
            footers.add(plain(footer));
        }

        String last() {
            return footers.getLast();
        }
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private final Map<UUID, FakeViewer> online = new HashMap<>();
    private final Map<UUID, Integer> claims = new HashMap<>();
    private final Map<UUID, List<CompletableFuture<Optional<Wallet>>>> reads = new HashMap<>();
    private final List<Runnable> mainThread = new ArrayList<>();
    private final List<UUID> failures = new ArrayList<>();
    private final Set<UUID> everOpened = new HashSet<>();
    private int max = 100;

    private final TabBoard board = new TabBoard(
            id -> {
                CompletableFuture<Optional<Wallet>> read = new CompletableFuture<>();
                reads.computeIfAbsent(id, key -> new ArrayList<>()).add(read);
                return read;
            },
            mainThread::add,
            (id, failure) -> failures.add(id),
            id -> Optional.ofNullable(online.get(id)),
            id -> claims.getOrDefault(id, 0),
            () -> online.size(),
            () -> max);

    private FakeViewer join(UUID id, String name) {
        FakeViewer viewer = new FakeViewer(name);
        online.put(id, viewer);
        everOpened.add(id);
        board.open(id);
        board.renderAll();
        return viewer;
    }

    /** Completes the player's latest balance read and runs the main-thread hand-over. */
    private void balanceRead(UUID id, long minor) {
        reads.get(id).getLast().complete(Optional.of(new Wallet(id, Money.ofMinor(minor), 0, 0)));
        runMainThread();
    }

    private void runMainThread() {
        List<Runnable> queued = List.copyOf(mainThread);
        mainThread.clear();
        queued.forEach(Runnable::run);
    }

    @Test
    void theHeaderIsTheSlabByteLogoWithoutAutomation() {
        FakeViewer byeolan = join(BYEOLAN, "Byeolan");

        assertEquals("\n✦ SLABBYTE ✦\nSURVIVAL • ECONOMY\n" + TabLayout.DIVIDER, byeolan.headers.getFirst());
        assertFalse(byeolan.headers.getFirst().contains("AUTOMATION"));
    }

    @Test
    void aPlayerSeesTheirOwnBalanceAndClaims() {
        claims.put(BYEOLAN, 2);
        FakeViewer byeolan = join(BYEOLAN, "Byeolan");
        assertTrue(byeolan.last().contains("Balance: -"), "shown at once, before the wallet is read");

        balanceRead(BYEOLAN, 1_250_000);

        String footer = byeolan.last();
        assertTrue(footer.contains("YOUR PROFILE\nPlayer: Byeolan\nBalance: $12,500\nClaims: 2\n"), footer);
        assertTrue(footer.contains("SERVER INFO\nOnline: 1/100\nPing: 32 ms\nWorld: Survival\n"), footer);
    }

    @Test
    void differentPlayersSeeTheirOwnNumbers() {
        claims.put(BYEOLAN, 2);
        claims.put(LUNA, 1);
        FakeViewer byeolan = join(BYEOLAN, "Byeolan");
        FakeViewer luna = join(LUNA, "Luna");
        luna.ping = 120;
        luna.world = "Nether";

        balanceRead(BYEOLAN, 1_250_000);
        balanceRead(LUNA, 1_250);
        board.renderAll();

        assertTrue(byeolan.last().contains("Player: Byeolan\nBalance: $12,500\nClaims: 2"), byeolan.last());
        assertTrue(byeolan.last().contains("Ping: 32 ms\nWorld: Survival"));
        assertTrue(luna.last().contains("Player: Luna\nBalance: $12.50\nClaims: 1"), luna.last());
        assertTrue(luna.last().contains("Ping: 120 ms\nWorld: Nether"));
        assertFalse(luna.last().contains("Byeolan"));
        assertFalse(byeolan.last().contains("$12.50"));
    }

    @Test
    void theOnlineCountFollowsJoinsAndQuits() {
        FakeViewer byeolan = join(BYEOLAN, "Byeolan");
        assertTrue(byeolan.last().contains("Online: 1/100"));

        join(LUNA, "Luna");
        assertTrue(byeolan.last().contains("Online: 2/100"), "updated when someone joins");

        board.close(LUNA);
        online.remove(LUNA);
        board.renderAll();
        assertTrue(byeolan.last().contains("Online: 1/100"), "and when they leave");

        max = 24;
        board.renderAll();
        assertTrue(byeolan.last().contains("Online: 1/24"));
    }

    @Test
    void pingIsTheViewersOwnAndIsRefreshed() {
        FakeViewer byeolan = join(BYEOLAN, "Byeolan");
        assertTrue(byeolan.last().contains("Ping: 32 ms"));

        byeolan.ping = 210;
        board.refreshAll();

        assertTrue(byeolan.last().contains("Ping: 210 ms"));
    }

    @Test
    void changingWorldShowsTheNewWorld() {
        FakeViewer byeolan = join(BYEOLAN, "Byeolan");

        byeolan.world = "The End";
        board.render(BYEOLAN);

        assertTrue(byeolan.last().contains("World: The End"), byeolan.last());
    }

    @Test
    void aFailedWalletReadShowsADashAndIsLoggedOnce() {
        FakeViewer byeolan = join(BYEOLAN, "Byeolan");
        balanceRead(BYEOLAN, 50_000);
        assertTrue(byeolan.last().contains("Balance: $500"));

        board.refreshAll();
        reads.get(BYEOLAN).getLast().completeExceptionally(new IllegalStateException("database closed"));
        runMainThread();
        assertTrue(byeolan.last().contains("Balance: -"), "never a stale or made-up amount");

        board.refreshAll();
        reads.get(BYEOLAN).getLast().completeExceptionally(new IllegalStateException("still closed"));
        runMainThread();
        assertEquals(List.of(BYEOLAN), failures, "one log line, not one per refresh");
    }

    @Test
    void anUnchangedDashboardIsNotSentAgain() {
        FakeViewer byeolan = join(BYEOLAN, "Byeolan");
        balanceRead(BYEOLAN, 100);
        int sent = byeolan.footers.size();

        board.refreshAll();
        balanceRead(BYEOLAN, 100);
        board.renderAll();

        assertEquals(sent, byeolan.footers.size());
    }

    @Test
    void afterQuittingNothingMoreIsSentAndALateReadIsDropped() {
        FakeViewer byeolan = join(BYEOLAN, "Byeolan");
        int sent = byeolan.footers.size();

        board.close(BYEOLAN);
        online.remove(BYEOLAN);
        balanceRead(BYEOLAN, 999_999);
        board.refreshAll();
        board.renderAll();

        assertEquals(sent, byeolan.footers.size());
        assertFalse(board.isOpen(BYEOLAN));
        assertTrue(board.open().isEmpty(), "nothing of the player is kept");
    }

    @Test
    void rejoiningStartsAFreshDashboard() {
        join(BYEOLAN, "Byeolan");
        balanceRead(BYEOLAN, 1_250_000);
        board.close(BYEOLAN);
        online.remove(BYEOLAN);

        FakeViewer again = join(BYEOLAN, "Byeolan");

        assertEquals(1, again.footers.size(), "sent at once on the new login");
        assertTrue(again.last().contains("Balance: -"), "the old login's balance is not reused");
        balanceRead(BYEOLAN, 1_250_000);
        assertTrue(again.last().contains("Balance: $12,500"));
    }

    @Test
    void aPlayerWhoVanishedWithoutAQuitIsClosedOnTheNextRender() {
        join(BYEOLAN, "Byeolan");
        online.remove(BYEOLAN);

        board.refreshAll();

        assertFalse(board.isOpen(BYEOLAN));
        assertEquals(1, reads.get(BYEOLAN).size(), "no read for someone who is gone");
    }
}
