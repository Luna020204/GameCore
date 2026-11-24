package com.ourserver.gamecore.tab;

import com.ourserver.gamecore.claims.ActiveClaim;
import com.ourserver.gamecore.claims.Claim;
import com.ourserver.gamecore.claims.ClaimArea;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TabDashboardTest {

    @Test
    void turnedOffItTouchesNothingAndSendsNoHeaderOrFooter() {
        List<String> calls = new ArrayList<>();
        Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> {
                    calls.add(method.getName());
                    return method.getName().equals("getLogger") ? Logger.getLogger("test") : null;
                });
        List<UUID> shown = new ArrayList<>();
        TabBoard board = new TabBoard(id -> new java.util.concurrent.CompletableFuture<>(), Runnable::run, (id, e) -> { },
                id -> Optional.of(new TabBoard.Viewer() {
                    public String name() { return "x"; }
                    public int pingMillis() { return 0; }
                    public String world() { return "Survival"; }
                    public void show(net.kyori.adventure.text.Component header, net.kyori.adventure.text.Component footer) {
                        shown.add(id);
                    }
                }), id -> 0, () -> 1, () -> 1);

        boolean started = new TabDashboard(plugin, new TabSettings(false, 80), board).start();

        assertFalse(started);
        assertEquals(List.of("getLogger"), calls, "no listener, no timer, no player is looked at");
        assertTrue(shown.isEmpty());
    }

    @Test
    void theDashboardNeverTouchesScoreboardsOrTheListItself() throws Exception {
        // The sidebar gives each player a scoreboard; teams and name tags live there too. The dashboard
        // must only use the header and footer, so no Paper call it makes may reach a scoreboard or list name.
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/ourserver/gamecore/tab/TabDashboard.java"));
        for (String forbidden : List.of("Scoreboard", "setScoreboard", "getScoreboard", "playerListName",
                "setPlayerListName", "Team", "hidePlayer", "listPlayer")) {
            assertFalse(source.contains(forbidden), forbidden);
        }
        assertTrue(source.contains("sendPlayerListHeaderAndFooter"));
    }

    @Test
    void onlyActiveClaimsAreCounted() {
        UUID owner = UUID.randomUUID();
        long now = 1_000_000;
        ActiveClaim active = claim(owner, now - 10, now + 10);
        ActiveClaim expired = claim(owner, now - 20, now - 1);

        assertEquals(1, TabDashboard.activeClaims(List.of(active, expired), now));
        assertEquals(0, TabDashboard.activeClaims(List.of(), now));
    }

    private static ActiveClaim claim(UUID owner, long createdAt, long expiresAt) {
        UUID world = UUID.randomUUID();
        return new ActiveClaim(new Claim(UUID.randomUUID(), owner, new ClaimArea(world, 0, 0, 15, 15), createdAt, expiresAt),
                Map.of());
    }
}
