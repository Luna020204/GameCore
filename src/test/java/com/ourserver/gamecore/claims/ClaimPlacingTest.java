package com.ourserver.gamecore.claims;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code /claim here}: the square that follows the player, its buttons, and the overlap check. */
class ClaimPlacingTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID OTHER_WORLD = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final long NOW = 1_800_000_000_000L;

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
    void theSquareIsCentredOnThePlayer() {
        assertEquals(ClaimArea.between(WORLD, -16, -16, 15, 15), ClaimCommand.square(WORLD, 0, 0, 32));
        assertEquals(ClaimArea.between(WORLD, 98, -52, 102, -48), ClaimCommand.square(WORLD, 100, -50, 5));
        assertEquals(1024, ClaimCommand.square(WORLD, 7, 7, ClaimCommand.DEFAULT_SIDE).area(),
                "the default square is the largest starter claim");
        assertEquals(StarterVoucher.around(WORLD, 3, 4), ClaimCommand.square(WORLD, 3, 4, 32));
    }

    @Test
    void theLargestSideFitsTheAreaAPlayerMayHold() {
        long side = ClaimCommand.MAX_SIDE;
        assertTrue(side * side <= ClaimService.MAX_TOTAL_AREA);
        assertTrue((side + 1) * (side + 1) > ClaimService.MAX_TOTAL_AREA);
        assertTrue(ClaimCommand.SIDES.stream().allMatch(s -> s >= ClaimCommand.MIN_SIDE && s <= side));
    }

    @Test
    void theMessageOffersClaimCancelAndTheOtherSizes() {
        Component message = ClaimCommand.placingMessage(32);
        String text = PlainTextComponentSerializer.plainText().serialize(message);

        assertTrue(text.startsWith("A 32 × 32 claim outline now follows you."), text);
        assertTrue(text.contains("[Claim here] [Cancel]"), text);
        assertTrue(text.contains("Size: [16] [32] [48] [64] [96] [128]"), text);
        assertFalse(text.contains("|"), "the game font draws | like l");
        assertEquals(List.of("/claim place", "/claim cancel", "/claim here 16", "/claim here 48", "/claim here 64",
                "/claim here 96", "/claim here 128"), commands(message), "the current size has no button");
    }

    @Test
    void overlapCountsOnlyActiveClaimsInTheSameWorld() {
        ClaimIndex index = new ClaimIndex();
        index.put(new ActiveClaim(new Claim(UUID.randomUUID(), UUID.randomUUID(),
                ClaimArea.between(WORLD, 0, 0, 9, 9), NOW - 1_000, NOW + 1_000), Map.of()));
        index.put(new ActiveClaim(new Claim(UUID.randomUUID(), UUID.randomUUID(),
                ClaimArea.between(WORLD, 100, 100, 109, 109), NOW - 2_000, NOW - 1_000), Map.of()));

        assertTrue(index.overlapsActive(ClaimArea.between(WORLD, 9, 9, 40, 40), NOW), "one shared corner block");
        assertFalse(index.overlapsActive(ClaimArea.between(WORLD, 10, 0, 40, 40), NOW), "touching edges only");
        assertFalse(index.overlapsActive(ClaimArea.between(WORLD, 90, 90, 120, 120), NOW), "that claim expired");
        assertFalse(index.overlapsActive(ClaimArea.between(OTHER_WORLD, 0, 0, 9, 9), NOW));
    }
}
