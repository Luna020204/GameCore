package com.ourserver.gamecore.guide;

import com.mojang.brigadier.tree.CommandNode;
import com.ourserver.gamecore.claims.ClaimPricing;
import com.ourserver.gamecore.claims.ClaimService;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The text of every /guide page, and the command tree, without a server. */
class GuidePagesTest {

    private static String plain(GuidePages.Topic topic) {
        return PlainTextComponentSerializer.plainText().serialize(GuidePages.page(topic));
    }

    @ParameterizedTest
    @EnumSource(GuidePages.Topic.class)
    void everyPageRendersWithoutLeftoverTags(GuidePages.Topic topic) {
        String text = plain(topic);

        assertFalse(text.isBlank());
        for (String tag : List.of("<gray>", "<white>", "<gold>", "<yellow>", "<red>", "</")) {
            assertFalse(text.contains(tag), topic + " shows the tag " + tag);
        }
    }

    @Test
    void theOverviewPointsToEveryOtherPage() {
        String text = plain(GuidePages.Topic.OVERVIEW);

        for (GuidePages.Topic topic : GuidePages.Topic.values()) {
            if (topic != GuidePages.Topic.OVERVIEW) {
                assertTrue(text.contains("/guide " + topic.word()), "missing /guide " + topic.word());
            }
        }
        assertTrue(text.contains("ender chest is safe"));
        assertTrue(text.startsWith("How this server works SURVIVAL · ECONOMY · AUTOMATION\n"), text);
    }

    @ParameterizedTest
    @EnumSource(GuidePages.Topic.class)
    void noPageNamesAnOldCurrency(GuidePages.Topic topic) {
        String text = plain(topic);

        for (String old : List.of("Lux", "coin", "Coin")) {
            assertFalse(text.contains(old), topic + " still says " + old);
        }
    }

    @Test
    void theClaimPageUsesTheGamesOwnNumbers() {
        String text = plain(GuidePages.Topic.CLAIM);

        assertTrue(text.contains("claims land up to 32 × 32 (1,024 blocks) for 7 days. After that, renew it with dollars"), text);
        assertTrue(text.contains("1,024 blocks cost $615 for 3 days, $1,291 for 7 and $4,608 for 30"), text);
        assertTrue(text.contains("You can have " + ClaimService.MAX_ACTIVE_CLAIMS + " claims."));
        assertTrue(text.contains("warned 24 hours before"));
        assertTrue(text.contains("again for 30 minutes"));
        assertEquals("615.00", ClaimPricing.price(1024, 3).format(), "the example above assumes these prices");
    }

    @Test
    void commandArgumentsShowTheirAngleBrackets() {
        String claim = plain(GuidePages.Topic.CLAIM);

        assertTrue(claim.contains("/claim trust <player> manager or member"), claim);
        assertTrue(claim.contains("/claim renew <days> (3, 7 or 30)"), claim);
        assertTrue(plain(GuidePages.Topic.TERMINAL).contains("/terminal recipient <player>"));
    }

    @Test
    void theCondensePageAndTerminalRecipeMatchTheRules() {
        String condense = plain(GuidePages.Topic.CONDENSE);
        String terminal = plain(GuidePages.Topic.TERMINAL);

        assertTrue(condense.contains("Fill all 9 slots of a crafting table with 64 bone meal each (576 in total)"), condense);
        assertTrue(terminal.contains("Top: Iron Block, Redstone Dust, Iron Block"));
        assertTrue(terminal.contains("Middle: Hopper, Chest, Hopper"));
        assertTrue(terminal.contains("Bottom: Gold Ingot, Redstone Comparator, Gold Ingot"));
        assertTrue(terminal.contains("Every 60 seconds"));
        assertTrue(terminal.contains("only while its owner is online"));
    }

    @Test
    void theCommandHasOneLiteralPerTopic() {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> method.getName().equals("isEnabled") ? Boolean.TRUE : null);

        CommandNode<CommandSourceStack> node = new GuideCommand(plugin).build();
        Set<String> children = node.getChildren().stream().map(CommandNode::getName).collect(Collectors.toSet());

        assertEquals("guide", node.getName());
        assertEquals(Set.of("claim", "sell", "condense", "terminal"), children);
        assertTrue(node.getCommand() != null, "/guide alone shows the overview");
        assertEquals("gamecore.guide", GuideCommand.PERMISSION);
    }

    @Test
    void noPageUsesAPipeBecauseTheGameFontDrawsItLikeAnL() {
        for (GuidePages.Topic topic : GuidePages.Topic.values()) {
            assertFalse(plain(topic).contains("|"), topic + " contains |");
        }
    }

    @Test
    void theShippedConfigWelcomesPlayersToSlabByte() throws Exception {
        org.bukkit.configuration.file.YamlConfiguration config;
        try (java.io.InputStream in = GuidePagesTest.class.getResourceAsStream("/config.yml")) {
            config = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                    new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
        }

        assertEquals("SlabByte", config.getString(GuideCommand.SERVER_NAME_KEY));
        assertTrue(PlainTextComponentSerializer.plainText().serialize(
                GuideCommand.firstJoin(config.getString(GuideCommand.SERVER_NAME_KEY))).startsWith("Welcome to SlabByte!"));
    }

    @Test
    void theFirstJoinHintNamesTheCommand() {
        assertTrue(PlainTextComponentSerializer.plainText().serialize(GuideCommand.FIRST_JOIN).contains("/guide"));
        assertTrue(PlainTextComponentSerializer.plainText().serialize(GuideCommand.FIRST_JOIN).startsWith("Welcome! "));
        assertTrue(PlainTextComponentSerializer.plainText().serialize(GuideCommand.firstJoin(" SlabByte "))
                .startsWith("Welcome to SlabByte! Type /guide"));
        assertTrue(PlainTextComponentSerializer.plainText().serialize(GuideCommand.firstJoin("<red>X"))
                .startsWith("Welcome to <red>X!"), "the name is text, not MiniMessage");
    }
}
