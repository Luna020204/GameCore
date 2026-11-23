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

/** The "claim this area?" prompt shown after both corners are set. */
class ClaimConfirmPromptTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000001");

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
    void aStarterSizedAreaOffersTheStarterEveryRentalAndCancel() {
        Component prompt = ClaimCommand.prompt(ClaimArea.between(WORLD, 0, 0, 31, 31), true, true);
        String text = PlainTextComponentSerializer.plainText().serialize(prompt);

        assertTrue(text.startsWith("Claim this area? 32 × 32 = 1024 blocks"), text);
        assertTrue(text.contains("[Free starter claim, 7 days] [3 days: 615.00 coins] [7 days: 1291.00 coins]"
                + " [30 days: 4608.00 coins] [Cancel]"), text);
        assertTrue(text.contains("Until you choose, the corners cannot be moved."), text);
        assertEquals(List.of("/claim starter confirm", "/claim buy 3 confirm", "/claim buy 7 confirm",
                "/claim buy 30 confirm", "/claim cancel"), commands(prompt));
    }

    @Test
    void withoutAPaperOnlyTheStarterAndABuyButtonAreOffered() {
        Component prompt = ClaimCommand.prompt(ClaimArea.between(WORLD, 0, 0, 31, 31), true, false);
        String text = PlainTextComponentSerializer.plainText().serialize(prompt);

        assertTrue(text.contains("Renting land needs a Claim Paper. [Buy a Claim Paper]"), text);
        assertEquals(List.of("/claim starter confirm", "/claim cancel", "/claim paper"), commands(prompt));
    }

    @Test
    void withoutTheVoucherThereIsNoStarterButton() {
        Component prompt = ClaimCommand.prompt(ClaimArea.between(WORLD, 0, 0, 31, 31), false, true);

        assertEquals(List.of("/claim buy 3 confirm", "/claim buy 7 confirm", "/claim buy 30 confirm", "/claim cancel"),
                commands(prompt));
    }

    @Test
    void anAreaTooBigForTheStarterLeavesItsButtonOut() {
        Component prompt = ClaimCommand.prompt(ClaimArea.between(WORLD, 0, 0, 32, 31), true, true);

        assertEquals(List.of("/claim buy 3 confirm", "/claim buy 7 confirm", "/claim buy 30 confirm", "/claim cancel"),
                commands(prompt));
    }
}
