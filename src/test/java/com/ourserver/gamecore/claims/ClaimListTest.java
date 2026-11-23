package com.ourserver.gamecore.claims;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** /claim list numbers the active claims oldest first, each with a teleport button. */
class ClaimListTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final long NOW = 1_800_000_000_000L;

    private static Claim claim(int x, long createdAt, long expiresAt) {
        return new Claim(UUID.randomUUID(), OWNER, ClaimArea.between(WORLD, x, 0, x + 15, 15), createdAt, expiresAt);
    }

    private static List<String> commands(Component component) {
        List<String> found = new ArrayList<>();
        ClickEvent click = component.clickEvent();
        if (click != null && click.action() == ClickEvent.Action.RUN_COMMAND) {
            found.add(((ClickEvent.Payload.Text) click.payload()).value());
        }
        component.children().forEach(child -> found.addAll(commands(child)));
        return found;
    }

    @Test
    void activeClaimsAreNumberedOldestFirstWithTeleportButtons() {
        Claim newer = claim(100, NOW - 1_000, NOW + 10_000);
        Claim expired = claim(200, NOW - 9_000, NOW - 1);
        Claim older = claim(0, NOW - 5_000, NOW + 10_000);

        List<Claim> active = ClaimCommand.active(List.of(newer, expired, older), NOW);
        assertEquals(List.of(older, newer), active);

        Component list = ClaimCommand.claimList(active);
        String text = PlainTextComponentSerializer.plainText().serialize(list);
        assertTrue(text.startsWith("Your active claims (2):"), text);
        assertTrue(text.contains("1. 0,0 to 15,15 (256 blocks)"), text);
        assertTrue(text.contains("2. 100,0 to 115,15 (256 blocks)"), text);
        assertTrue(text.contains("[Teleport]"), text);
        assertEquals(List.of("/claim tp 1", "/claim tp 2"), commands(list));
    }

    @Test
    void noClaimsSaysSo() {
        assertEquals("You have no active claims.",
                PlainTextComponentSerializer.plainText().serialize(ClaimCommand.claimList(List.of())));
    }
}
