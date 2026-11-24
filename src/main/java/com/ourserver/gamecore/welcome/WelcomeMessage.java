package com.ourserver.gamecore.welcome;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

import java.util.List;
import java.util.Locale;

/**
 * The lines of the chat welcome, top to bottom: a border, WELCOME TO SLABBYTE, the tagline, a greeting,
 * a clickable /guide pointer and a closing border. Cyan, mint and gold, with RGB gradients. Each line is
 * short enough for the default chat width, so none wraps.
 *
 * <p>Chat cannot be edited once sent: Paper can delete only signed player messages, not system messages
 * like these. So the "animation" is the lines arriving one after another ({@link WelcomeSessions}), and
 * what is left in the player's chat history is exactly these lines, once each.
 */
public final class WelcomeMessage {

    public static final TextColor CYAN = TextColor.color(0x2EE6FF);
    public static final TextColor MINT = TextColor.color(0x5CFFB5);
    public static final TextColor GOLD = TextColor.color(0xFFC94A);

    static final String TAGLINE = "SURVIVAL • ECONOMY • AUTOMATION";
    static final String GREETING = "Your adventure begins here!";
    static final String BORDER = "✦ ━━━━━━━━━━━━━━━━━━━━━━━━━━━━ ✦";

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final TagResolver COLORS = TagResolver.resolver(
            Placeholder.styling("cyan", CYAN), Placeholder.styling("mint", MINT), Placeholder.styling("gold", GOLD));
    private static final String C = CYAN.asHexString();
    private static final String M = MINT.asHexString();
    private static final String G = GOLD.asHexString();

    private WelcomeMessage() {
    }

    /** {@code "WELCOME TO SLABBYTE"}, or just {@code "WELCOME"} when the server has no name. */
    static String headline(String serverName) {
        String name = serverName.strip();
        return name.isEmpty() ? "WELCOME" : "WELCOME TO " + name.toUpperCase(Locale.ROOT);
    }

    /** The finished welcome, one component per chat line; the server name is plain text, not MiniMessage. */
    public static List<Component> lines(String serverName) {
        return List.of(
                MINI_MESSAGE.deserialize("<gradient:" + C + ":" + M + ":" + G + ">" + BORDER + "</gradient>"),
                MINI_MESSAGE.deserialize("  <bold><gradient:" + C + ":" + G + "><headline></gradient></bold>",
                        Placeholder.unparsed("headline", headline(serverName))),
                MINI_MESSAGE.deserialize("  <mint>" + TAGLINE.replace("•", "<gold>•</gold>"), COLORS),
                MINI_MESSAGE.deserialize("  <gold>✧</gold> <white>" + GREETING + "</white> <gold>✧", COLORS),
                MINI_MESSAGE.deserialize("  <gray>New here? Click "
                        + "<click:run_command:'/guide'><hover:show_text:'<gray>Open the server guide'>"
                        + "<cyan><u>/guide</u></cyan></hover></click><gray> to get started.", COLORS),
                MINI_MESSAGE.deserialize("<gradient:" + G + ":" + M + ":" + C + ">" + BORDER + "</gradient>"));
    }
}
