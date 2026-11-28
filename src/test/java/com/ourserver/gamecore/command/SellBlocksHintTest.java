package com.ourserver.gamecore.command;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** /sell inventory with only blocks says how to sell them instead of "nothing". */
class SellBlocksHintTest {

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
    void theHintOffersASellBlocksButton() {
        String text = PlainTextComponentSerializer.plainText().serialize(SellCommand.BLOCKS_HINT);
        assertTrue(text.startsWith("/sell inventory sells only iron, gold and bone meal"), text);
        assertTrue(text.contains("[Sell my blocks]"), text);
        assertEquals(List.of("/sell blocks"), commands(SellCommand.BLOCKS_HINT));
    }
}
