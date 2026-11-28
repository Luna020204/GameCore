package com.ourserver.gamecore.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import com.ourserver.gamecore.economy.MarketResource;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.Reason;
import com.ourserver.gamecore.economy.SaleQuote;
import com.ourserver.gamecore.economy.SaleResult;
import com.ourserver.gamecore.economy.SellService;
import com.ourserver.gamecore.economy.TransactionId;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.TreeMap;

/**
 * {@code /sell hand}, {@code /sell inventory}, {@code /sell preview} (GC-204; the GDD's proposed
 * commands, not yet approved). Sells the sender's own resources to the server through
 * {@link SellService}.
 *
 * <p>A sale takes the items out of the inventory first, on the main thread, then pays on the
 * database thread:
 * <ul>
 *   <li>Paid: the items are gone and the player is told the amount.</li>
 *   <li>Refused (nothing bought, too small, wallet refused): the items are given back.</li>
 *   <li>Failed: the payout may or may not have been committed, so the sale is retried once with the
 *       same transaction ID, which never pays twice. If that fails too, the items are kept back
 *       rather than risk a copy, and the log lists them for an admin to return (risk M1 in
 *       docs/market.md).</li>
 * </ul>
 * Each player has at most one sale or preview running.
 */
public final class SellCommand implements Listener {

    public static final String PERMISSION = "gamecore.sell";
    public static final String NAME = "sell";
    public static final String DESCRIPTION = "Sells your resources to the server";
    static final Reason REASON = Reason.of("market.sell");

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final Component PLAYERS_ONLY = MINI_MESSAGE.deserialize("<red>Only players can use this command.");
    private static final Component NO_PERMISSION =
            MINI_MESSAGE.deserialize("<red>You don't have permission to use this command.");
    private static final Component BUSY = MINI_MESSAGE.deserialize("<yellow>Your last sale is still being processed.");
    private static final Component NOTHING = MINI_MESSAGE.deserialize("<yellow>You have nothing the server buys.");
    static final Component BLOCKS_HINT = MINI_MESSAGE.deserialize(
            "<yellow>/sell inventory sells only iron, gold and bone meal, so your building blocks stay safe.</yellow>"
                    + " <green><click:run_command:'/sell blocks'><hover:show_text:'Sell every block you carry'>[Sell my blocks]"
                    + "</hover></click></green> <gray>or hold one and use /sell hand.");
    private static final Component FAILED = MINI_MESSAGE.deserialize(
            "<red>The sale could not be completed. Your items were kept safe; please tell an admin.");
    private static final Component PREVIEW_FAILED =
            MINI_MESSAGE.deserialize("<red>Could not get prices. Please try again in a moment.");
    private static final Component RETURNED = MINI_MESSAGE.deserialize("<yellow>Your items were given back.");

    private final SellService sales;
    private final CustomItemIdentifier identifier;
    private final SellableItems sellable;
    private final Plugin plugin;
    private final Set<UUID> busy = ConcurrentHashMap.newKeySet();
    // Items to give back to players who logged out before their refused sale came back. Kept only
    // in memory, so a restart loses them; each one is also logged.
    private final Map<UUID, List<ItemStack>> pendingReturns = new ConcurrentHashMap<>();

    public SellCommand(SellService sales, CustomItemIdentifier identifier, SellableItems sellable, Plugin plugin) {
        this.sales = Objects.requireNonNull(sales, "sales");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
        this.sellable = Objects.requireNonNull(sellable, "sellable");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> usage(context.getSource().getSender()))
                .then(Commands.literal("hand").executes(context -> run(context, Mode.HAND)))
                .then(Commands.literal("inventory").executes(context -> run(context, Mode.INVENTORY)))
                .then(Commands.literal("blocks").executes(context -> run(context, Mode.BLOCKS)))
                .then(Commands.literal("preview").executes(context -> run(context, Mode.PREVIEW)))
                .build();
    }

    private int usage(CommandSender sender) {
        sender.sendMessage(MINI_MESSAGE.deserialize(
                "<gray>/sell hand <dark_gray>-</dark_gray> sell what you hold\n"
                        + "/sell inventory <dark_gray>-</dark_gray> sell your iron, gold and bone meal\n"
                        + "/sell blocks <dark_gray>-</dark_gray> sell every block in your inventory\n"
                        + "/sell preview <dark_gray>-</dark_gray> see what your inventory would pay"));
        return Command.SINGLE_SUCCESS;
    }

    private int run(CommandContext<CommandSourceStack> context, Mode mode) {
        // The sender, not the executor: only the player who typed it sells their own items.
        CommandSender sender = context.getSource().getSender();
        if (!(sender instanceof Player player)) {
            sender.sendMessage(PLAYERS_ONLY);
            return 0;
        }
        if (!player.hasPermission(PERMISSION)) {
            sender.sendMessage(NO_PERMISSION);
            return 0;
        }
        UUID id = player.getUniqueId();
        List<Slot> slots = sellableSlots(player.getInventory(), mode);
        if (slots.isEmpty()) {
            if (mode == Mode.INVENTORY && !sellableSlots(player.getInventory(), Mode.BLOCKS).isEmpty()) {
                // Blocks are left alone on purpose; say how to sell them instead of "nothing".
                player.sendMessage(BLOCKS_HINT);
                return 0;
            }
            player.sendMessage(mode == Mode.BLOCKS
                    ? MINI_MESSAGE.deserialize("<yellow>You carry no blocks the server buys.") : NOTHING);
            return 0;
        }
        if (!busy.add(id)) {
            player.sendMessage(BUSY);
            return 0;
        }
        Map<MarketResource, Long> quantities = quantities(slots);
        if (mode == Mode.PREVIEW) {
            start(id, () -> sales.quote(quantities), (quote, failure) -> showQuote(id, quote, failure));
            return Command.SINGLE_SUCCESS;
        }
        // Take the items before paying, so the same items can never be sold twice.
        PlayerInventory inventory = player.getInventory();
        List<ItemStack> taken = new ArrayList<>(slots.size());
        for (Slot slot : slots) {
            taken.add(slot.item().clone());
            inventory.setItem(slot.index(), null);
        }
        TransactionId transaction = TransactionId.of("sell:" + UUID.randomUUID());
        start(id, () -> sales.sell(transaction, id, quantities, REASON),
                (result, failure) -> afterSale(id, transaction, quantities, taken, result, failure, true));
        return Command.SINGLE_SUCCESS;
    }

    private List<Slot> sellableSlots(PlayerInventory inventory, Mode mode) {
        List<Slot> slots = new ArrayList<>();
        if (mode == Mode.HAND) {
            int index = inventory.getHeldItemSlot();
            addIfSellable(slots, index, inventory.getItem(index), mode);
            return slots;
        }
        // Storage slots only: armour and the off hand are never sold.
        ItemStack[] storage = inventory.getStorageContents();
        for (int index = 0; index < storage.length; index++) {
            addIfSellable(slots, index, storage[index], mode);
        }
        return slots;
    }

    private void addIfSellable(List<Slot> slots, int index, ItemStack item, Mode mode) {
        if (item == null || item.isEmpty()) {
            return;
        }
        sellable.classify(item.getType(), item.getAmount(), identifier.identify(item))
                .filter(found -> sales.buys(found.resource()))
                .filter(found -> mode == Mode.HAND || mode == Mode.PREVIEW || found.block() == (mode == Mode.BLOCKS))
                .ifPresent(found -> slots.add(new Slot(index, item, found)));
    }

    private static Map<MarketResource, Long> quantities(List<Slot> slots) {
        Map<MarketResource, Long> quantities = new TreeMap<>();
        for (Slot slot : slots) {
            quantities.merge(slot.sellable().resource(), slot.sellable().rawQuantity(), Math::addExact);
        }
        return quantities;
    }

    // Runs the database call and brings its result back to the main thread.
    private <T> void start(UUID id, java.util.function.Supplier<CompletableFuture<T>> call,
                           java.util.function.BiConsumer<T, Throwable> onMainThread) {
        CompletableFuture<T> future;
        try {
            future = call.get();
        } catch (RuntimeException e) {
            future = CompletableFuture.failedFuture(e);
        }
        future.whenComplete((value, failure) -> {
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> onMainThread.accept(value, failure));
            } catch (RuntimeException e) {
                // The plugin is being disabled; run it here so nothing is silently lost.
                onMainThread.accept(value, failure);
            }
        });
    }

    private void afterSale(UUID id, TransactionId transaction, Map<MarketResource, Long> quantities, List<ItemStack> taken,
                           SaleResult result, Throwable failure, boolean firstTry) {
        if (failure != null) {
            if (firstTry && plugin.isEnabled()) {
                plugin.getLogger().log(Level.WARNING, "/sell " + transaction.value() + " for " + id
                        + " failed; retrying with the same transaction ID", failure);
                start(id, () -> sales.sell(transaction, id, quantities, REASON),
                        (retried, again) -> afterSale(id, transaction, quantities, taken, retried, again, false));
                return;
            }
            busy.remove(id);
            plugin.getLogger().log(Level.SEVERE, "/sell " + transaction.value() + " for " + id
                    + " failed twice; its payout is unknown, so these items were kept back: " + describe(taken)
                    + ". Check the ledger for this transaction ID before returning them.", failure);
            tell(id, FAILED);
            return;
        }
        busy.remove(id);
        switch (result) {
            case SaleResult.Sold sold -> tell(id, sold(quantities, sold));
            case SaleResult.AlreadySold already -> tell(id, MINI_MESSAGE.deserialize("<green>Sold for <amount>.",
                    Placeholder.unparsed("amount", already.entry().amount().display())));
            case SaleResult.Rejected rejected -> {
                giveBack(id, taken);
                tell(id, MINI_MESSAGE.deserialize("<yellow><reason>", Placeholder.unparsed("reason", explain(rejected))));
            }
        }
    }

    private void showQuote(UUID id, SaleQuote quote, Throwable failure) {
        busy.remove(id);
        if (failure != null) {
            plugin.getLogger().log(Level.WARNING, "/sell preview for " + id + " failed", failure);
            tell(id, PREVIEW_FAILED);
            return;
        }
        StringBuilder text = new StringBuilder("<gray>Your inventory would sell for about <green><total></green>:");
        List<net.kyori.adventure.text.minimessage.tag.resolver.TagResolver> resolvers = new ArrayList<>();
        resolvers.add(Placeholder.unparsed("total", quote.total().display()));
        int line = 0;
        for (Map.Entry<MarketResource, Money> part : quote.parts().entrySet()) {
            text.append("\n<gray>- <r").append(line).append(">: <a").append(line).append(">");
            resolvers.add(Placeholder.unparsed("r" + line, displayName(part.getKey())));
            resolvers.add(Placeholder.unparsed("a" + line, part.getValue().display()));
            line++;
        }
        text.append("\n<dark_gray>Prices fall as more is sold; the real sale may pay less.");
        tell(id, MINI_MESSAGE.deserialize(text.toString(),
                net.kyori.adventure.text.minimessage.tag.resolver.TagResolver.resolver(resolvers)));
    }

    // Says what was sold, not just the total: a playtest showed players selling the stack in their
    // hand without noticing it was not the one they meant.
    private static Component sold(Map<MarketResource, Long> quantities, SaleResult.Sold sold) {
        List<net.kyori.adventure.text.minimessage.tag.resolver.TagResolver> resolvers = new ArrayList<>();
        StringBuilder text = new StringBuilder("<green>Sold for <total>:");
        resolvers.add(Placeholder.unparsed("total", sold.total().display()));
        List<String> lines = soldLines(quantities, sold.parts());
        for (int i = 0; i < lines.size(); i++) {
            text.append("\n<gray>- <l").append(i).append(">");
            resolvers.add(Placeholder.unparsed("l" + i, lines.get(i)));
        }
        return MINI_MESSAGE.deserialize(text.toString(),
                net.kyori.adventure.text.minimessage.tag.resolver.TagResolver.resolver(resolvers));
    }

    /** One line per resource sold, such as {@code 64 bone meal: $2.55}. Condensed items count as raw. */
    static List<String> soldLines(Map<MarketResource, Long> quantities, Map<MarketResource, Money> parts) {
        List<String> lines = new ArrayList<>();
        for (Map.Entry<MarketResource, Money> part : new TreeMap<>(parts).entrySet()) {
            long quantity = quantities.getOrDefault(part.getKey(), 0L);
            lines.add(quantity + " " + displayName(part.getKey()) + ": " + part.getValue().display());
        }
        return lines;
    }

    static String displayName(MarketResource resource) {
        return resource.code().replace('_', ' ');
    }

    static String explain(SaleResult.Rejected rejected) {
        return switch (rejected.reason()) {
            case NOTHING_TO_SELL -> "You have nothing the server buys.";
            case NOT_BOUGHT -> "The server does not buy that right now.";
            case TOO_SMALL -> "That is worth less than $0.01. Sell more at once.";
            case TOO_LARGE -> "That sale is too large. Sell less at once.";
            case WALLET -> "Your wallet could not receive the payment.";
        };
    }

    private void giveBack(UUID id, List<ItemStack> items) {
        Player player = plugin.getServer().getPlayer(id);
        if (player == null || !player.isOnline()) {
            pendingReturns.merge(id, new ArrayList<>(items), (a, b) -> {
                a.addAll(b);
                return a;
            });
            plugin.getLogger().warning("/sell refund for " + id + " is waiting for them to log in: " + describe(items));
            return;
        }
        give(player, items);
        player.sendMessage(RETURNED);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        List<ItemStack> items = pendingReturns.remove(event.getPlayer().getUniqueId());
        if (items != null) {
            give(event.getPlayer(), items);
            event.getPlayer().sendMessage(RETURNED);
        }
    }

    // Whatever does not fit is dropped at the player's feet, so nothing is lost.
    private static void give(Player player, List<ItemStack> items) {
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(items.toArray(ItemStack[]::new));
        leftover.values().forEach(item -> player.getWorld().dropItem(player.getLocation(), item));
    }

    private void tell(UUID id, Component message) {
        Player player = plugin.getServer().getPlayer(id);
        if (player != null) {
            player.sendMessage(message);
        }
    }

    private static String describe(List<ItemStack> items) {
        List<String> parts = new ArrayList<>();
        for (ItemStack item : items) {
            parts.add(item.getAmount() + "x " + item.getType().getKey().getKey()
                    + (item.hasItemMeta() && item.getItemMeta().hasItemName() ? " (custom)" : ""));
        }
        return String.join(", ", parts);
    }

    private enum Mode {
        HAND, INVENTORY, BLOCKS, PREVIEW
    }

    private record Slot(int index, ItemStack item, SellableItems.Sellable sellable) {
    }
}
