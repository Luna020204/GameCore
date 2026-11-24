package com.ourserver.gamecore.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.economy.MarketBoard;
import com.ourserver.gamecore.economy.MarketPrice;
import com.ourserver.gamecore.economy.Money;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * {@code /market} (GC-206): the server's current buy price of each resource, with an arrow for its
 * trend and its change over 24 hours (GDD 3.3). Volumes and the price function are not shown.
 * A player gets a read-only chest view ({@link MarketMenu}); {@code /market text} and the console get
 * chat lines. A player has at most one lookup running.
 */
public final class MarketCommand {

    public static final String PERMISSION = "gamecore.market";
    public static final String NAME = "market";
    public static final String DESCRIPTION = "Shows the server's current buy prices";

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final Component EMPTY = MINI_MESSAGE.deserialize("<yellow>The server is not buying anything right now.");
    private static final Component FAILED =
            MINI_MESSAGE.deserialize("<red>Could not read the market. Please try again in a moment.");
    private static final Component BUSY = MINI_MESSAGE.deserialize("<yellow>Still reading the market.");

    private final MarketBoard board;
    private final Plugin plugin;
    private final Set<UUID> busy = ConcurrentHashMap.newKeySet();
    private final MarketMenu menu;

    public MarketCommand(MarketBoard board, Plugin plugin) {
        this.board = Objects.requireNonNull(board, "board");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.menu = new MarketMenu(board, plugin);
    }

    /** The chest view's listener, to register with the plugin manager. */
    public org.bukkit.event.Listener menuListener() {
        return menu;
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> run(context.getSource().getSender(), true))
                .then(Commands.literal("text").executes(context -> run(context.getSource().getSender(), false)))
                .build();
    }

    // A player gets the chest view unless they asked for text; the console always gets text.
    private int run(CommandSender sender, boolean menuForPlayers) {
        UUID id = sender instanceof Player player ? player.getUniqueId() : null;
        if (id != null && !busy.add(id)) {
            sender.sendMessage(BUSY);
            return 0;
        }
        board.prices().whenComplete((prices, failure) -> {
            Runnable reply = () -> {
                if (id != null) {
                    busy.remove(id);
                }
                if (failure != null) {
                    plugin.getLogger().log(Level.WARNING, "/" + NAME + " could not read the market", failure);
                    sender.sendMessage(FAILED);
                } else if (id == null || plugin.getServer().getPlayer(id) != null) {
                    if (prices.isEmpty()) {
                        sender.sendMessage(EMPTY);
                    } else if (menuForPlayers && sender instanceof Player player) {
                        menu.open(player, prices);
                    } else {
                        sender.sendMessage(board(prices));
                    }
                }
            };
            try {
                plugin.getServer().getScheduler().runTask(plugin, reply);
            } catch (RuntimeException e) {
                if (id != null) {
                    busy.remove(id);
                }
            }
        });
        return Command.SINGLE_SUCCESS;
    }

    /** Why a sale does not pay exactly the shown price times the quantity. */
    static final String PAYOUT_NOTE = "Each price is for the next item. A sale pays its total, rounded down to the cent.";

    static Component board(List<MarketPrice> prices) {
        StringBuilder text = new StringBuilder("<gold>Server buy prices</gold> <dark_gray>(price per item, 24h change)");
        List<TagResolver> resolvers = new ArrayList<>();
        for (int i = 0; i < prices.size(); i++) {
            MarketPrice price = prices.get(i);
            text.append("\n<gray>- <n").append(i).append(">: <white><p").append(i).append("></white> ")
                    .append(switch (price.trend()) {
                        case UP -> "<green>▲ ";
                        case DOWN -> "<red>▼ ";
                        case STEADY -> "<gray>- ";
                        case UNKNOWN -> "<gray>";
                    })
                    .append("<c").append(i).append(">");
            resolvers.add(Placeholder.unparsed("n" + i, SellCommand.displayName(price.resource())));
            resolvers.add(Placeholder.unparsed("p" + i, Money.displayRate(price.priceNow())));
            resolvers.add(Placeholder.unparsed("c" + i, changeText(price)));
        }
        text.append("\n<dark_gray>Prices fall as more is sold and recover as sales age past 24 hours.");
        // The price is the next item's, to four decimals; a sale pays the area under the curve,
        // rounded down to the cent (PricingEngine.settle), so price × quantity is not the payout.
        text.append("\n<dark_gray>" + PAYOUT_NOTE);
        return MINI_MESSAGE.deserialize(text.toString(), TagResolver.resolver(resolvers));
    }

    /** {@code +1.25%}, {@code -0.40%} or {@code 0.00%}; {@code -} until a full day of prices is known (GDD 3.4). */
    static String changeText(MarketPrice price) {
        if (price.trend() == MarketPrice.Trend.UNKNOWN) {
            return "-";
        }
        String number = price.changePercent().toPlainString();
        return (price.changePercent().signum() > 0 ? "+" : "") + number + "%";
    }
}
