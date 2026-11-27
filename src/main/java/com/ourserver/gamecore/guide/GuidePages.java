package com.ourserver.gamecore.guide;

import com.ourserver.gamecore.claims.ClaimPricing;
import com.ourserver.gamecore.claims.ClaimService;
import com.ourserver.gamecore.compression.CompressionTier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;

import java.util.Locale;

/**
 * The pages of {@code /guide}: the beta's main loop (GDD 1, 9.4) in the order a new player meets
 * it. The numbers come from the constants the game itself uses, so the guide cannot drift from the
 * rules when one changes. The one exception, {@link #TERMINAL_SELL_SECONDS}, is checked by a test.
 */
public final class GuidePages {

    /** How often a terminal sells. TerminalSellCycle is package-private, so a test in its package checks they match. */
    public static final long TERMINAL_SELL_SECONDS = 60;

    /** The server's tagline, under the overview's heading. */
    static final String TAGLINE = "SURVIVAL · ECONOMY · AUTOMATION";

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final int STACK = 64;
    private static final long EXAMPLE_AREA = 32L * 32L;

    /** One page per topic; {@link #OVERVIEW} is {@code /guide} with no topic. */
    public enum Topic {
        OVERVIEW, CLAIM, SELL, CONDENSE, TERMINAL;

        /** The word typed after {@code /guide}. */
        public String word() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private GuidePages() {
    }

    public static Component page(Topic topic) {
        return MINI_MESSAGE.deserialize(text(topic));
    }

    /** The page as MiniMessage text. Nothing a player typed goes into it; a literal {@code <} is escaped. */
    static String text(Topic topic) {
        return switch (topic) {
            case OVERVIEW -> overview();
            case CLAIM -> claim();
            case SELL -> sell();
            case CONDENSE -> condense();
            case TERMINAL -> terminal();
        };
    }

    private static String overview() {
        return "<gold>How this server works</gold> <dark_gray>" + TAGLINE + "</dark_gray>"
                + "\n<gray>1. <white>Claim land</white> so nobody can break your blocks or open your chests. <yellow>/guide claim"
                + "\n<gray>2. <white>Build farms</white> and sell what they make to the server. <yellow>/guide sell"
                + "\n<gray>3. <white>Condense bone meal</white> into one Condensed Bone Meal. <yellow>/guide condense"
                + "\n<gray>4. <white>Build an Auto-Sell Terminal</white> that sells while you are online. <yellow>/guide terminal"
                + "\n<gray>5. <white>Renew your claim</white> before it runs out. <yellow>/guide claim"
                + "\n<red>PvP is on everywhere, and you drop everything when you die.</red> <gray>Your ender chest is safe.";
    }

    private static String claim() {
        long days = ClaimService.STARTER_DURATION.toDays();
        return "<gold>Claims</gold>"
                + "\n<gray>A <white>Claim Paper</white> claims land up to 32 × 32 ("
                + number(ClaimService.STARTER_MAX_AREA) + " blocks) for " + days + " days. After that, renew it with dollars (below)."
                + "\n<gray>Right-click it: an outline follows you. Stand where you want it and click"
                + " <white>[Claim here]</white>. The paper is used up. A claim covers the full height."
                + "\n<gray>New players get one free paper, the Starter Claim Voucher. Buy more with"
                + " <white>/claim paper</white>. You can have " + ClaimService.MAX_ACTIVE_CLAIMS + " claims."
                + "\n<gray><white>/claim trust \\<player> manager</white> or <white>member</white> shares it. "
                + "<white>/claim list</white> and <white>/claim info</white> show what you have, and"
                + " <white>/claim tp \\<number></white> takes you to one of your claims."
                + "\n<yellow>You are warned " + ClaimService.EXPIRY_WARNING.toHours() + " hours before a claim expires."
                + " When it expires, protection ends at once and anyone may loot it.</yellow>"
                + " <gray>Nobody, not even you, can claim that ground again for "
                + ClaimService.LOCKOUT.toMinutes() + " minutes. Stand in it and type <white>/claim renew \\<days></white>"
                + " (3, 7 or 30) in time. For example " + number(EXAMPLE_AREA) + " blocks cost " + coins(EXAMPLE_AREA, 3)
                + " for 3 days, " + coins(EXAMPLE_AREA, 7) + " for 7 and " + coins(EXAMPLE_AREA, 30) + " for 30.";
    }

    private static String sell() {
        return "<gold>Selling</gold>"
                + "\n<gray><white>/sell hand</white> sells what you hold, <white>/sell inventory</white> sells your iron,"
                + " gold and bone meal, <white>/sell blocks</white> sells every block you carry, and"
                + " <white>/sell preview</white> shows what you would get without selling."
                + "\n<gray>Every placeable block sells; common ones like cobblestone pay very little, rare ores much more."
                + "\n<gray><white>/market</white> shows the server's buy prices. Prices fall as more is sold and"
                + " recover as those sales age past 24 hours."
                + "\n<gray><white>/balance</white> shows your balance in dollars. Claims are paid from it.";
    }

    private static String condense() {
        long raw = CompressionTier.TIER_1.rawAmount();
        return "<gold>Condensing</gold>"
                + "\n<gray>Fill all " + (raw / STACK) + " slots of a crafting table with " + STACK + " bone meal each ("
                + number(raw) + " in total) to make <white>1 Condensed Bone Meal</white>."
                + "\n<gray>It sells for the same as " + number(raw) + " bone meal, and you need one for an"
                + " Auto-Sell Terminal. It cannot be turned back into bone meal.";
    }

    private static String terminal() {
        return "<gold>Auto-Sell Terminal</gold>"
                + "\n<gray>First craft a <white>Terminal Frame</white>:"
                + "\n<gray>  Top: <white>Iron Block, Redstone Dust, Iron Block"
                + "\n<gray>  Middle: <white>Hopper, Chest, Hopper"
                + "\n<gray>  Bottom: <white>Gold Ingot, Redstone Comparator, Gold Ingot"
                + "\n<gray>Then put the Frame and 1 Condensed Bone Meal anywhere in a crafting table."
                + "\n<gray>Place it and feed it with hoppers. Every " + TERMINAL_SELL_SECONDS + " seconds it sells what is"
                + " inside, but only while its owner is online. Nothing is sold while they are away."
                + "\n<gray>Look at it and type <white>/terminal info</white>. <white>/terminal recipient \\<player></white>"
                + " chooses who is paid, and <white>/terminal pause</white> and <white>/terminal resume</white> stop and"
                + " start it."
                + "\n<red>Outside a claim anyone can break it and take its stock.";
    }

    private static String number(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    /** A claim price as players see every amount, such as {@code $1,291}. */
    private static String coins(long area, int days) {
        return ClaimPricing.price(area, days).display();
    }
}
