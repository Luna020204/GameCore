package com.ourserver.gamecore.report;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.economy.MarketPriceHistory;
import com.ourserver.gamecore.economy.Money;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;

/**
 * {@code /gcecon [hours]}: money issued and taken back over the last hours, by reason, and each
 * player's sale income against their claim spending (GDD 3.4, GDD 1). Admins only; reads the ledger
 * on the database thread and replies on the main thread.
 */
public final class EconomyReportCommand {

    public static final String NAME = "gcecon";
    public static final String PERMISSION = "gamecore.admin";
    public static final String DESCRIPTION = "Shows money issued and taken back, and claim costs against sale income";
    static final int DEFAULT_HOURS = 24;
    static final int MAX_HOURS = 24 * 30;

    private final DatabaseManager database;
    private final MarketPriceHistory prices;
    private final Plugin plugin;

    public EconomyReportCommand(DatabaseManager database, MarketPriceHistory prices, Plugin plugin) {
        this.database = Objects.requireNonNull(database, "database");
        this.prices = Objects.requireNonNull(prices, "prices");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> run(context.getSource().getSender(), DEFAULT_HOURS))
                .then(Commands.argument("hours", IntegerArgumentType.integer(1, MAX_HOURS))
                        .executes(context -> run(context.getSource().getSender(), IntegerArgumentType.getInteger(context, "hours"))))
                .build();
    }

    private int run(CommandSender sender, int hours) {
        long since = System.currentTimeMillis() - hours * 3_600_000L;
        UUID player = sender instanceof Player p ? p.getUniqueId() : null;
        database.submit(connection -> EconomyFlowQuery.read(connection, since))
                .thenCombine(prices.ranges(since), Report::new).whenComplete((result, failure) -> {
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (failure != null) {
                        plugin.getLogger().log(Level.WARNING, "/" + NAME + " could not read the ledger", failure);
                    }
                    // A player who left meanwhile gets nothing; the console always gets the reply.
                    if (player != null && plugin.getServer().getPlayer(player) == null) {
                        return;
                    }
                    sender.sendMessage(failure != null
                            ? Component.text("Could not read the ledger. See the server log.", NamedTextColor.RED)
                            : report(result.flow(), hours).appendNewline().append(ranges(result.ranges())));
                });
            } catch (RuntimeException e) {
                // The plugin is disabling.
            }
        });
        return Command.SINGLE_SUCCESS;
    }

    private record Report(EconomyFlow flow, List<MarketPriceHistory.PriceRange> ranges) {
    }

    /** GDD 9.5: how far each price moved in the period, from the 10-minute samples. */
    static Component ranges(List<MarketPriceHistory.PriceRange> ranges) {
        if (ranges.isEmpty()) {
            return Component.text("No price samples in this period.", NamedTextColor.GRAY);
        }
        Component text = Component.text("Sampled prices (coins per raw item):", NamedTextColor.GRAY);
        for (MarketPriceHistory.PriceRange range : ranges) {
            text = text.appendNewline().append(Component.text("  " + range.resource().code() + " low "
                    + perItem(range.lowMinor()) + ", high " + perItem(range.highMinor()) + " (" + range.samples()
                    + " samples)", NamedTextColor.GRAY));
        }
        return text;
    }

    private static String perItem(BigDecimal minor) {
        return minor.movePointLeft(2).setScale(4, RoundingMode.HALF_UP).toPlainString();
    }

    static Component report(EconomyFlow flow, int hours) {
        Component text = Component.text("Economy, last " + hours + "h", NamedTextColor.GOLD)
                .append(Component.text(" (admin adjustments shown apart)", NamedTextColor.DARK_GRAY));
        long playMinted = flow.mintedMinor(false);
        long playSunk = flow.sunkMinor(false);
        text = text.appendNewline().append(section("Issued by play", "+", playMinted, flow.minted(), NamedTextColor.GREEN));
        text = text.appendNewline().append(section("Taken back by play", "-", playSunk, flow.sunk(), NamedTextColor.RED));
        if (!flow.moved().isEmpty()) {
            long moved = flow.moved().stream().mapToLong(EconomyFlow.ReasonTotal::minor).sum();
            text = text.appendNewline().append(section("Moved between players", "", moved, flow.moved(), NamedTextColor.GRAY));
        }
        long net = playMinted - playSunk;
        text = text.appendNewline().append(Component.text("Net from play: ", NamedTextColor.GRAY))
                .append(Component.text(signed(net), net >= 0 ? NamedTextColor.GREEN : NamedTextColor.RED))
                .append(Component.text(" coins", NamedTextColor.GRAY));
        long adminNet = (flow.mintedMinor(true) - playMinted) - (flow.sunkMinor(true) - playSunk);
        if (adminNet != 0 || hasAdmin(flow.minted()) || hasAdmin(flow.sunk())) {
            text = text.append(Component.text("; admin adjustments " + signed(adminNet) + " coins", NamedTextColor.DARK_GRAY));
        }
        text = text.appendNewline().append(players(flow.players()));
        return text;
    }

    private static Component section(String title, String sign, long totalMinor, List<EconomyFlow.ReasonTotal> totals,
                                     NamedTextColor color) {
        Component line = Component.text(title + ": ", NamedTextColor.GRAY)
                .append(Component.text(sign + coins(totalMinor), color));
        StringBuilder parts = new StringBuilder();
        for (EconomyFlow.ReasonTotal total : totals) {
            parts.append(parts.isEmpty() ? " (" : ", ").append(total.reason()).append(' ').append(coins(total.minor()))
                    .append(" in ").append(total.entries()).append(total.isAdmin() ? ", admin" : "");
        }
        if (!parts.isEmpty()) {
            parts.append(')');
        }
        return line.append(Component.text(parts.toString(), NamedTextColor.DARK_GRAY));
    }

    private static Component players(List<EconomyFlow.PlayerFlow> players) {
        if (players.isEmpty()) {
            return Component.text("No player sold to the server or paid for a claim.", NamedTextColor.GRAY);
        }
        Component text = Component.text("Players (sale income / claim spending):", NamedTextColor.GRAY);
        for (EconomyFlow.PlayerFlow player : players) {
            text = text.appendNewline()
                    .append(Component.text("  " + player.name(), NamedTextColor.WHITE))
                    .append(Component.text(" " + coins(player.saleIncomeMinor()) + " / " + coins(player.claimSpendMinor())
                            + " " + coverage(player), NamedTextColor.GRAY));
        }
        return text;
    }

    /** How many times sale income covers claim spending, or a note when there is nothing to compare. */
    static String coverage(EconomyFlow.PlayerFlow player) {
        if (player.claimSpendMinor() == 0) {
            return "(no claim spending)";
        }
        long hundredths = Math.floorDiv(player.saleIncomeMinor() * 100, player.claimSpendMinor());
        return "(income covers claims " + (hundredths / 100) + "." + String.format("%02d", hundredths % 100) + "x)";
    }

    private static boolean hasAdmin(List<EconomyFlow.ReasonTotal> totals) {
        return totals.stream().anyMatch(EconomyFlow.ReasonTotal::isAdmin);
    }

    private static String coins(long minor) {
        return Money.ofMinor(minor).format();
    }

    private static String signed(long minor) {
        return (minor >= 0 ? "+" : "-") + coins(Math.abs(minor));
    }
}
