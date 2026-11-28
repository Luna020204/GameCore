package com.ourserver.gamecore.command;

import com.ourserver.gamecore.economy.LedgerEntry;
import com.ourserver.gamecore.economy.Money;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * What {@code /balance history} shows: a player's own ledger entries, newest first, one line each
 * with the signed amount, what it was for, how long ago, and the balance right after it (GDD 3.1:
 * the wallet and its unchangeable ledger; 6.1: checking the wallet).
 *
 * <p>Only reads entries the player paid or received, so it shows nothing about anyone else's
 * wallet. The other side of a transfer is not named either.
 */
final class BalanceHistory {

    /** Entries on one page. */
    static final int PER_PAGE = 8;
    /** Highest page number. {@code PER_PAGE * MAX_PAGE + 1} must stay within one ledger read (100). */
    static final int MAX_PAGE = 10;

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    // Reason codes written on main today. Anything else (an older or newer code) is shown as its code.
    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("market.sell", "Sold to the server"),
            Map.entry("terminal.sell", "Auto-Sell Terminal payout"),
            Map.entry("claim.purchase", "Claim purchase"),
            Map.entry("claim.renewal", "Claim renewal"),
            Map.entry("claim.paper", "Claim Paper"),
            Map.entry("trade.purchase", "Player market"),
            Map.entry("trade.fee", "Player market fee"),
            Map.entry("shop.buy", "Server shop"),
            Map.entry("admin.grant", "Added by an admin"),
            Map.entry("admin.take", "Removed by an admin"),
            Map.entry("admin.reset", "Reset by an admin"));

    private BalanceHistory() {
    }

    /** Rows to read for {@code page}: the page itself, everything newer, and one more to know if an older page exists. */
    static int rowsToRead(int page) {
        checkPage(page);
        return page * PER_PAGE + 1;
    }

    /**
     * The reply for one page.
     *
     * @param newestFirst the viewer's entries, newest first, as {@link #rowsToRead} asked for
     */
    static Component page(List<LedgerEntry> newestFirst, UUID viewer, int page, long now) {
        Objects.requireNonNull(newestFirst, "newestFirst");
        Objects.requireNonNull(viewer, "viewer");
        checkPage(page);
        int from = (page - 1) * PER_PAGE;
        if (newestFirst.size() <= from) {
            return MINI_MESSAGE.deserialize(page == 1 ? "<yellow>No transactions yet."
                    : "<yellow>No transactions on page " + page + ". Try <white>/balance history</white>.");
        }
        int to = Math.min(newestFirst.size(), from + PER_PAGE);
        Component reply = MINI_MESSAGE.deserialize("<gold>Wallet history, page " + page + " <gray>(newest first)");
        for (LedgerEntry entry : newestFirst.subList(from, to)) {
            reply = reply.appendNewline().append(line(entry, viewer, now));
        }
        if (newestFirst.size() > to) {
            reply = reply.appendNewline().append(MINI_MESSAGE.deserialize(page < MAX_PAGE
                    ? "<dark_gray>Older: /balance history " + (page + 1)
                    : "<dark_gray>Older entries are not shown here."));
        }
        return reply;
    }

    static Component line(LedgerEntry entry, UUID viewer, long now) {
        boolean received = entry.to().filter(viewer::equals).isPresent();
        boolean paid = entry.from().filter(viewer::equals).isPresent();
        if (received == paid) {
            throw new IllegalArgumentException("Entry " + entry.entryId() + " is not one side of " + viewer);
        }
        OptionalLong after = received ? entry.toBalanceAfter() : entry.fromBalanceAfter();
        String color = received ? "green" : "red";
        return MINI_MESSAGE.deserialize("<" + color + ">" + (received ? "+" : "-") + "<amount></" + color + "> "
                        + "<gray><label></gray> <dark_gray>· <ago> · balance <after>",
                Placeholder.unparsed("amount", entry.amount().display()),
                Placeholder.unparsed("label", label(entry.reason().code())),
                Placeholder.unparsed("ago", ago(entry.createdAt(), now)),
                Placeholder.unparsed("after", Money.ofMinor(after.orElseThrow()).display()));
    }

    static String label(String reasonCode) {
        return LABELS.getOrDefault(reasonCode, reasonCode);
    }

    /** {@code just now}, {@code 12m ago}, {@code 5h ago} (under 2 days), {@code 3d ago}. A time in the future reads as now. */
    static String ago(long then, long now) {
        long minutes = Math.max(0, now - then) / 60_000;
        if (minutes < 1) {
            return "just now";
        }
        if (minutes < 60) {
            return minutes + "m ago";
        }
        long hours = minutes / 60;
        return hours < 48 ? hours + "h ago" : (hours / 24) + "d ago";
    }

    private static void checkPage(int page) {
        if (page < 1 || page > MAX_PAGE) {
            throw new IllegalArgumentException("page must be 1-" + MAX_PAGE + ", got " + page);
        }
    }
}
