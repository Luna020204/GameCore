package com.ourserver.gamecore.tab;

import com.ourserver.gamecore.economy.Money;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.World;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * The TAB header and footer. The client centres every line, so nothing here pads with spaces, and
 * every line is short (the widest is the divider) so the list never grows wider than it needs to.
 * Values a player can choose, such as their name, go in as plain text, never as MiniMessage.
 */
final class TabLayout {

    static final TextColor CYAN = TextColor.color(0x2EE6FF);
    static final TextColor MINT = TextColor.color(0x5CFFB5);
    static final TextColor GOLD = TextColor.color(0xFFC94A);

    /** Only the in-game part of the brand: the server-wide tagline also names automation. */
    static final String TAGLINE = "SURVIVAL • ECONOMY";
    static final String DIVIDER = "━━━━━━━━━━━━━━━━━━━━━━";
    /** Shown for a balance that is unknown, missing or could not be read, like the sidebar. */
    static final String NONE = "-";

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final String C = CYAN.asHexString();
    private static final String M = MINT.asHexString();
    private static final String G = GOLD.asHexString();
    private static final TagResolver COLORS = TagResolver.resolver(
            Placeholder.styling("cyan", CYAN), Placeholder.styling("mint", MINT), Placeholder.styling("gold", GOLD));

    private static final Component HEADER = MINI_MESSAGE.deserialize(
            "\n<gold>✦</gold> <bold><gradient:" + C + ":" + M + ":" + G + ">SLABBYTE</gradient></bold> <gold>✦</gold>"
                    + "\n<mint>" + TAGLINE.replace("•", "<gold>•</gold>") + "</mint>"
                    + "\n<dark_gray>" + DIVIDER + "</dark_gray>",
            COLORS);

    private TabLayout() {
    }

    static Component header() {
        return HEADER;
    }

    static Component footer(TabView view) {
        return MINI_MESSAGE.deserialize("<dark_gray>" + DIVIDER + "</dark_gray>"
                        + "\n<gold><bold>YOUR PROFILE</bold></gold>"
                        + "\n<gray>Player: <white><player></white>"
                        + "\n<gray>Balance: <mint><balance></mint>"
                        + "\n<gray>Claims: <white><claims></white>"
                        + "\n"
                        + "\n<cyan><bold>SERVER INFO</bold></cyan>"
                        + "\n<gray>Online: <white><online></white>/<max>"
                        + "\n<gray>Ping: <ping_color><ping> ms</ping_color>"
                        + "\n<gray>World: <white><world></white>"
                        + "\n<dark_gray>" + DIVIDER + "</dark_gray>\n",
                TagResolver.resolver(COLORS,
                        Placeholder.unparsed("player", view.player()),
                        Placeholder.unparsed("balance", view.balance().map(Money::display).orElse(NONE)),
                        Placeholder.unparsed("claims", Integer.toString(view.claims())),
                        Placeholder.unparsed("online", Integer.toString(view.online())),
                        Placeholder.unparsed("max", Integer.toString(view.maxPlayers())),
                        Placeholder.unparsed("ping", Integer.toString(Math.max(0, view.pingMillis()))),
                        Placeholder.styling("ping_color", pingColor(view.pingMillis())),
                        Placeholder.unparsed("world", view.world())));
    }

    /** Mint under 100 ms, gold under 250 ms, red above. */
    static TextColor pingColor(int pingMillis) {
        if (pingMillis < 100) {
            return MINT;
        }
        return pingMillis < 250 ? GOLD : TextColor.color(0xFF5C5C);
    }

    /**
     * A friendly name for a world: the server's main world is "Survival", the nether and the end are
     * "Nether" and "The End", and any other world is its name in words ({@code sky_spawn} is "Sky Spawn").
     */
    static String worldLabel(boolean mainWorld, World.Environment environment, String name) {
        if (mainWorld) {
            return "Survival";
        }
        return switch (environment) {
            case NETHER -> "Nether";
            case THE_END -> "The End";
            default -> {
                String words = Arrays.stream(name.split("[_\\-\\s:/]+"))
                        .filter(word -> !word.isEmpty())
                        .map(word -> word.substring(0, 1).toUpperCase(Locale.ROOT) + word.substring(1).toLowerCase(Locale.ROOT))
                        .collect(Collectors.joining(" "));
                yield words.isEmpty() ? name : words;
            }
        };
    }
}
