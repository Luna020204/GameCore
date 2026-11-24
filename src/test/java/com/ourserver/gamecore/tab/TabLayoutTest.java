package com.ourserver.gamecore.tab;

import com.ourserver.gamecore.economy.Money;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.World;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TabLayoutTest {

    private static final TabView BYEOLAN = new TabView("Byeolan", Optional.of(Money.ofMinor(1_250_000)), 2, 24, 100, 32,
            "Survival");

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static List<Component> flatten(Component root) {
        List<Component> all = new ArrayList<>();
        all.add(root);
        root.children().forEach(child -> all.addAll(flatten(child)));
        return all;
    }

    /** The colour of the part that shows {@code text}, searching depth first. */
    private static TextColor colorOf(Component root, String text) {
        for (Component part : flatten(root)) {
            if (part instanceof net.kyori.adventure.text.TextComponent t && t.content().contains(text)) {
                return part.color();
            }
        }
        throw new AssertionError("no part shows " + text);
    }

    private static Set<TextColor> colors(Component root) {
        Set<TextColor> colors = new HashSet<>();
        flatten(root).forEach(part -> {
            if (part.color() != null) {
                colors.add(part.color());
            }
        });
        return colors;
    }

    @Test
    void theHeaderIsTheLogoInCyanMintAndGold() {
        Component header = TabLayout.header();

        assertEquals("\n✦ SLABBYTE ✦\nSURVIVAL • ECONOMY\n" + TabLayout.DIVIDER, plain(header));
        assertTrue(colors(header).containsAll(Set.of(TabLayout.CYAN, TabLayout.MINT, TabLayout.GOLD)), colors(header).toString());
        assertTrue(flatten(header).stream().anyMatch(part -> part.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE));
        assertEquals(TabLayout.GOLD, colorOf(header, "✦"));
        assertEquals(TabLayout.MINT, colorOf(header, "SURVIVAL"));
    }

    @Test
    void theFooterShowsTheProfileAndServerInfo() {
        assertEquals(TabLayout.DIVIDER + "\nYOUR PROFILE\nPlayer: Byeolan\nBalance: $12,500\nClaims: 2\n\n"
                + "SERVER INFO\nOnline: 24/100\nPing: 32 ms\nWorld: Survival\n" + TabLayout.DIVIDER + "\n",
                plain(TabLayout.footer(BYEOLAN)));
    }

    @Test
    void amountsUseTheDollarFormatAndAnUnknownBalanceIsADash() {
        assertTrue(plain(TabLayout.footer(new TabView("A", Optional.of(Money.ofMinor(1250)), 0, 1, 1, 0, "Survival")))
                .contains("Balance: $12.50"));
        assertTrue(plain(TabLayout.footer(new TabView("A", Optional.empty(), 0, 1, 1, 0, "Survival")))
                .contains("Balance: -"));
    }

    @Test
    void sectionTitlesAndValuesHaveTheirColours() {
        Component footer = TabLayout.footer(BYEOLAN);

        assertEquals(TabLayout.GOLD, colorOf(footer, "YOUR PROFILE"));
        assertEquals(TabLayout.CYAN, colorOf(footer, "SERVER INFO"));
        assertEquals(TabLayout.MINT, colorOf(footer, "$12,500"));
    }

    @Test
    void pingIsColouredByHowGoodItIs() {
        assertEquals(TabLayout.MINT, TabLayout.pingColor(32));
        assertEquals(TabLayout.GOLD, TabLayout.pingColor(150));
        assertFalse(Set.of(TabLayout.MINT, TabLayout.GOLD).contains(TabLayout.pingColor(400)));
        assertTrue(plain(TabLayout.footer(new TabView("A", Optional.empty(), 0, 1, 1, -1, "Survival")))
                .contains("Ping: 0 ms"), "an unknown ping is not shown as negative");
    }

    @Test
    void aPlayerNameIsTextNotMiniMessage() {
        assertTrue(plain(TabLayout.footer(new TabView("<red>x", Optional.empty(), 0, 1, 1, 0, "<b>w")))
                .contains("Player: <red>x"));
    }

    @Test
    void noLineIsWiderThanTheDivider() {
        int widest = TabLayout.DIVIDER.length();
        for (Component part : List.of(TabLayout.header(), TabLayout.footer(new TabView("Abcdefghijklmnop",
                Optional.of(Money.ofMinor(Money.MAX_MINOR)), 3, 100, 100, 999, "Survival")))) {
            for (String line : plain(part).split("\n")) {
                assertTrue(line.length() <= widest + 12, line.length() + ": " + line);
            }
        }
    }

    @Test
    void worldsHaveFriendlyNames() {
        assertEquals("Survival", TabLayout.worldLabel(true, World.Environment.NORMAL, "world"));
        assertEquals("Nether", TabLayout.worldLabel(false, World.Environment.NETHER, "world_nether"));
        assertEquals("The End", TabLayout.worldLabel(false, World.Environment.THE_END, "world_the_end"));
        assertEquals("Sky Spawn", TabLayout.worldLabel(false, World.Environment.NORMAL, "sky_spawn"));
        assertEquals("Slabbyte Spawn", TabLayout.worldLabel(false, World.Environment.NORMAL, "slabbyte:spawn"));
        assertEquals("__", TabLayout.worldLabel(false, World.Environment.NORMAL, "__"));
    }
}
