package com.ourserver.gamecore.welcome;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the chat welcome says and how it is coloured. */
class WelcomeMessageTest {

    private static String plain(Component line) {
        return PlainTextComponentSerializer.plainText().serialize(line);
    }

    private static List<String> plain(List<Component> lines) {
        return lines.stream().map(WelcomeMessageTest::plain).toList();
    }

    /** Every component in a tree, depth first. */
    private static List<Component> flatten(Component root) {
        List<Component> all = new ArrayList<>();
        all.add(root);
        root.children().forEach(child -> all.addAll(flatten(child)));
        return all;
    }

    private static Set<TextColor> colors(Component line) {
        Set<TextColor> colors = new HashSet<>();
        for (Component part : flatten(line)) {
            if (part.color() != null) {
                colors.add(part.color());
            }
        }
        return colors;
    }

    @Test
    void theWelcomeSaysWhatTheDesignAsksFor() {
        assertEquals(List.of(
                "✦ ━━━━━━━━━━━━━━━━━━━━━━━━━━━━ ✦",
                "  WELCOME TO SLABBYTE",
                "  SURVIVAL • ECONOMY • AUTOMATION",
                "  ✧ Your adventure begins here! ✧",
                "  New here? Click /guide to get started.",
                "✦ ━━━━━━━━━━━━━━━━━━━━━━━━━━━━ ✦"), plain(WelcomeMessage.lines("SlabByte")));
    }

    @Test
    void theHeadlineUsesTheServerNameInCapitals() {
        assertEquals("  WELCOME TO TEST REALM", plain(WelcomeMessage.lines(" Test Realm ").get(1)));
        assertEquals("  WELCOME", plain(WelcomeMessage.lines("").get(1)), "no name, no dangling TO");
        assertEquals("  WELCOME TO <RED>X", plain(WelcomeMessage.lines("<red>x").get(1)), "the name is text, not MiniMessage");
    }

    @Test
    void theBordersAndHeadlineAreCyanMintGoldGradients() {
        List<Component> lines = WelcomeMessage.lines("SlabByte");
        Set<TextColor> top = colors(lines.get(0));
        assertTrue(top.contains(WelcomeMessage.CYAN) && top.contains(WelcomeMessage.GOLD), top.toString());
        assertTrue(top.size() > 10, "a gradient, not three flat colours: " + top.size());
        assertEquals(colors(lines.get(0)), colors(lines.get(5)), "the bottom border is the top one reversed");

        Component headline = lines.get(1);
        assertTrue(colors(headline).contains(WelcomeMessage.CYAN), "starts cyan");
        assertTrue(colors(headline).contains(WelcomeMessage.GOLD), "ends gold");
        assertTrue(flatten(headline).stream().anyMatch(part -> part.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE));

        assertTrue(colors(lines.get(2)).containsAll(Set.of(WelcomeMessage.MINT, WelcomeMessage.GOLD)), "mint tagline, gold dots");
        assertTrue(colors(lines.get(3)).contains(WelcomeMessage.GOLD));
    }

    @Test
    void guideIsAButtonThatRunsTheGuide() {
        Component pointer = WelcomeMessage.lines("SlabByte").get(4);
        List<Component> clickable = flatten(pointer).stream().filter(part -> part.clickEvent() != null).toList();

        assertFalse(clickable.isEmpty());
        for (Component part : clickable) {
            assertEquals(ClickEvent.Action.RUN_COMMAND, part.clickEvent().action());
            assertEquals("/guide", ((ClickEvent.Payload.Text) part.clickEvent().payload()).value());
            assertTrue(part.hoverEvent() != null, "says what clicking does");
        }
        assertEquals("/guide", clickable.stream().map(WelcomeMessageTest::plain).reduce("", String::concat));
        assertTrue(colors(pointer).contains(WelcomeMessage.CYAN));
    }

    @Test
    void noLineIsBlankRepeatedExceptTheBorderOrTooWideForChat() {
        List<String> lines = plain(WelcomeMessage.lines("SlabByte"));

        assertEquals(6, lines.size());
        assertEquals(lines.size() - 1, new HashSet<>(lines).size(), "only the two borders match");
        for (String line : lines) {
            assertFalse(line.isBlank());
            // The default chat box is 320 px; at about 6 px a character, 45 characters fit without wrapping.
            assertTrue(line.length() <= 45, line.length() + ": " + line);
            assertFalse(line.contains("|"), "the game font draws | like an l");
        }
    }
}
