package com.ourserver.gamecore.sidebar;

import com.ourserver.gamecore.claims.ActiveClaim;
import com.ourserver.gamecore.claims.Claim;
import com.ourserver.gamecore.claims.ClaimArea;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.sidebar.SidebarLines.ClaimSummary;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** MS-108: the lines below the sidebar title. */
class SidebarLinesTest {

    private static final long NOW = 1_800_000_000_000L;
    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID WORLD = UUID.randomUUID();
    private static final SidebarSettings DEFAULTS = SidebarSettings.parse(key -> null);

    private static List<String> plain(List<Component> lines) {
        return lines.stream().map(PlainTextComponentSerializer.plainText()::serialize).toList();
    }

    private static ActiveClaim claim(long createdAt, long expiresAt) {
        return new ActiveClaim(new Claim(UUID.randomUUID(), OWNER, ClaimArea.between(WORLD, 0, 0, 15, 15),
                createdAt, expiresAt), Map.of());
    }

    @Test
    void theDefaultSidebarShowsBalanceClaimsAndTheFooter() {
        List<String> lines = plain(SidebarLines.lines(DEFAULTS, Optional.of(Money.ofMinor(123_456)),
                new ClaimSummary(2, OptionalLong.of(NOW + 1)), NOW));

        assertEquals(List.of("", "Balance: " + Money.ofMinor(123_456).format(), "Claims: 2", "", "SURVIVAL SMP"), lines);
    }

    @Test
    void anUnknownBalanceIsADash() {
        List<String> lines = plain(SidebarLines.lines(DEFAULTS, Optional.empty(), ClaimSummary.NONE, NOW));

        assertEquals("Balance: -", lines.get(1));
        assertEquals("Claims: 0", lines.get(2));
    }

    @Test
    void theBalanceIsFormattedLikeBalanceCommand() {
        List<String> lines = plain(SidebarLines.lines(DEFAULTS, Optional.of(Money.ZERO), ClaimSummary.NONE, NOW));

        assertEquals("Balance: " + Money.ZERO.format(), lines.get(1));
    }

    @Test
    void linesCanBeHiddenAndTheExpiryShown() {
        Map<String, Object> values = new HashMap<>();
        values.put(SidebarSettings.SHOW_BALANCE_KEY, false);
        values.put(SidebarSettings.SHOW_CLAIM_EXPIRY_KEY, true);
        values.put(SidebarSettings.FOOTER_KEY, "");
        SidebarSettings settings = SidebarSettings.parse(values::get);

        assertEquals(List.of("", "Claims: 1", "Expires: 5 hours"), plain(SidebarLines.lines(settings,
                Optional.of(Money.ofMinor(1)), new ClaimSummary(1, OptionalLong.of(NOW + Duration.ofHours(5).toMillis())), NOW)));
        assertEquals(List.of("", "Claims: 0", "Expires: -"),
                plain(SidebarLines.lines(settings, Optional.empty(), ClaimSummary.NONE, NOW)));
    }

    @Test
    void onlyActiveClaimsAreCountedAndTheFirstExpiryIsKept() {
        long day = Duration.ofDays(1).toMillis();
        ClaimSummary summary = ClaimSummary.of(List.of(
                claim(NOW - day, NOW + 3 * day),
                claim(NOW - day, NOW + day),
                claim(NOW - 3 * day, NOW - day), // expired
                claim(NOW - day, NOW),           // expires exactly now: no longer active
                claim(NOW + day, NOW + 2 * day)), // not started yet
                NOW);

        assertEquals(2, summary.active());
        assertEquals(OptionalLong.of(NOW + day), summary.firstExpiry());
    }

    @Test
    void noClaimsIsZeroWithoutAnExpiry() {
        assertEquals(ClaimSummary.NONE, ClaimSummary.of(List.of(), NOW));
        assertEquals(ClaimSummary.NONE, ClaimSummary.of(List.of(claim(NOW - 2, NOW - 1)), NOW));
    }
}
