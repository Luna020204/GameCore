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
    void withAPaperOneButtonClaimsIt() {
        Component prompt = ClaimCommand.prompt(ClaimArea.between(WORLD, 0, 0, 31, 31), false, true);
        String text = PlainTextComponentSerializer.plainText().serialize(prompt);

        assertTrue(text.startsWith("Claim this area? 32 × 32 = 1024 blocks"), text);
        assertTrue(text.contains("[Claim it for 7 days] [Cancel]"), text);
        assertTrue(text.contains("uses up one Claim Paper. Until you choose, the corners cannot be moved."), text);
        assertEquals(List.of("/claim confirm", "/claim cancel"), commands(prompt));
    }

    @Test
    void theVoucherIsUsedBeforeAPaper() {
        String text = PlainTextComponentSerializer.plainText().serialize(
                ClaimCommand.prompt(ClaimArea.between(WORLD, 0, 0, 31, 31), true, true));

        assertTrue(text.contains("uses up your Starter Claim Voucher"), text);
    }

    @Test
    void withoutAPaperThereIsABuyButton() {
        Component prompt = ClaimCommand.prompt(ClaimArea.between(WORLD, 0, 0, 31, 31), false, false);
        String text = PlainTextComponentSerializer.plainText().serialize(prompt);

        assertTrue(text.contains("Claiming land needs a Claim Paper. [Buy a Claim Paper]"), text);
        assertEquals(List.of("/claim cancel", "/claim paper"), commands(prompt));
    }

    @Test
    void anAreaTooBigForOnePaperCannotBeClaimed() {
        Component prompt = ClaimCommand.prompt(ClaimArea.between(WORLD, 0, 0, 32, 31), true, true);
        String text = PlainTextComponentSerializer.plainText().serialize(prompt);

        assertTrue(text.contains("Too big: one Claim Paper covers up to 1024 blocks (32 × 32)."), text);
        assertEquals(List.of("/claim cancel"), commands(prompt));
    }
}
