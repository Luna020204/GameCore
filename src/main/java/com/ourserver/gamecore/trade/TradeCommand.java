package com.ourserver.gamecore.trade;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import com.ourserver.gamecore.economy.Money;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * {@code /ah}, the player market:
 *
 * <ul>
 *   <li>{@code /ah}: a chest view of everything players are selling, newest first. Clicking an item
 *       offers a [Buy] button in chat; clicking your own offers [Cancel].</li>
 *   <li>{@code /ah sell <price>}: puts the stack in your hand up for sale.</li>
 *   <li>{@code /ah buy <id>}, {@code /ah cancel <id>}, {@code /ah mine}, {@code /ah collect}.</li>
 * </ul>
 *
 * Bought items and returned listings are handed over at once when their owner is online, and
 * otherwise wait for {@code /ah collect}; a full inventory drops the rest at the player's feet.
 */
public final class TradeCommand implements Listener {

    public static final String NAME = "ah";
    public static final String PERMISSION = "gamecore.trade";
    public static final String DESCRIPTION = "The player market: buy and sell items with other players";

    static final int PAGE_SIZE = 45;
    static final int PREVIOUS = 45;
    static final int MINE = 48;
    static final int HELP = 49;
    static final int COLLECT = 50;
    static final int NEXT = 53;
    static final Money MAX_PRICE = Money.ofMinor(100_000_000_00L);
    /** Expired listings are returned to their sellers this often: once a minute. */
    public static final long EXPIRY_TICKS = 60 * 20L;

    private static final String VOUCHER_ID = "starter_claim_voucher";

    private final Plugin plugin;
    private final TradeService trade;
    private final CustomItemIdentifier identifier;
    private final Set<UUID> busy = ConcurrentHashMap.newKeySet();

    public TradeCommand(Plugin plugin, TradeService trade, CustomItemIdentifier identifier) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.trade = Objects.requireNonNull(trade, "trade");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION, List.of("auction"));
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> withPlayer(context, player -> open(player, 0)))
                .then(Commands.literal("sell")
                        .executes(context -> withPlayer(context, player -> player.sendMessage(usage())))
                        .then(Commands.argument("price", StringArgumentType.word())
                                .executes(context -> withPlayer(context, player -> sell(player,
                                        StringArgumentType.getString(context, "price"))))))
                .then(Commands.literal("buy").then(Commands.argument("id", LongArgumentType.longArg(1))
                        .executes(context -> withPlayer(context, player -> buy(player, LongArgumentType.getLong(context, "id"))))))
                .then(Commands.literal("cancel").then(Commands.argument("id", LongArgumentType.longArg(1))
                        .executes(context -> withPlayer(context, player -> cancel(player, LongArgumentType.getLong(context, "id"))))))
                .then(Commands.literal("mine").executes(context -> withPlayer(context, this::mine)))
                .then(Commands.literal("collect").executes(context -> withPlayer(context, this::collect)))
                .build();
    }

    private int withPlayer(CommandContext<CommandSourceStack> context, Consumer<Player> action) {
        CommandSender sender = context.getSource().getSender();
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Component.text("Only players can use the player market.", NamedTextColor.RED));
            return 0;
        }
        action.accept(player);
        return Command.SINGLE_SUCCESS;
    }

    Component usage() {
        return Component.text("Hold the item you want to sell and type /ah sell <price>, for example /ah sell 25."
                + " The server keeps " + trade.settings().feePercent() + "% of each sale.", NamedTextColor.YELLOW);
    }

    // ---- selling ------------------------------------------------------------------------------

    private void sell(Player player, String priceText) {
        Money price;
        try {
            price = Money.parse(priceText);
        } catch (IllegalArgumentException e) {
            player.sendMessage(Component.text("Write the price as a number, such as 25 or 2.50.", NamedTextColor.RED));
            return;
        }
        if (price.isZero() || price.minor() > MAX_PRICE.minor()) {
            player.sendMessage(Component.text("The price must be between 0.01 and " + MAX_PRICE.display() + ".", NamedTextColor.RED));
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand.isEmpty()) {
            player.sendMessage(usage());
            return;
        }
        if (identifier.identify(hand) instanceof CustomItemIdentification.Valid valid
                && valid.definition().id().equals(VOUCHER_ID)) {
            player.sendMessage(Component.text("A Starter Claim Voucher belongs to you alone and cannot be sold.", NamedTextColor.RED));
            return;
        }
        if (!busy.add(player.getUniqueId())) {
            player.sendMessage(Component.text("Your last market action is still being processed.", NamedTextColor.YELLOW));
            return;
        }
        ItemStack item = hand.clone();
        player.getInventory().setItemInMainHand(null);
        String name = name(item);
        UUID id = player.getUniqueId();
        Money fee = TradeService.fee(price, trade.settings().feePercent());
        later(trade.list(id, item.serializeAsBytes(), name, item.getAmount(), price), id, (result, failure) -> {
            busy.remove(id);
            Player online = plugin.getServer().getPlayer(id);
            if (failure != null || !(result instanceof TradeService.ListResult.Listed listed)) {
                if (failure != null) {
                    plugin.getLogger().log(Level.WARNING, "/ah sell failed for " + id, failure);
                }
                give(id, List.of(item));
                if (online != null) {
                    online.sendMessage(result instanceof TradeService.ListResult.TooMany tooMany
                            ? Component.text("You already have " + tooMany.max() + " items for sale. Sell or cancel one first"
                            + " (/ah mine).", NamedTextColor.RED)
                            : Component.text("Could not list the item; it was given back.", NamedTextColor.RED));
                }
                return;
            }
            if (online != null) {
                online.sendMessage(Component.text("Listed " + item.getAmount() + " × " + name + " for " + price.display()
                        + ". When it sells you get " + price.minus(fee).display() + " (" + trade.settings().feePercent()
                        + "% fee). It stays up for " + trade.settings().listingDuration().toHours() + " hours. ", NamedTextColor.GREEN)
                        .append(button("[Cancel]", NamedTextColor.RED, "/ah cancel " + listed.id(), "Take it back")));
            }
        });
    }

    // ---- browsing -----------------------------------------------------------------------------

    void open(Player player, int page) {
        UUID id = player.getUniqueId();
        later(trade.page(Math.max(0, page), PAGE_SIZE), id, (result, failure) -> {
            Player online = plugin.getServer().getPlayer(id);
            if (online == null) {
                return;
            }
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING, "/ah could not read listings", failure);
                online.sendMessage(Component.text("Could not read the market. Please try again.", NamedTextColor.RED));
                return;
            }
            View view = new View(page, result.total());
            long now = System.currentTimeMillis();
            List<TradeService.Listing> listings = result.listings();
            for (int slot = 0; slot < listings.size(); slot++) {
                TradeService.Listing listing = listings.get(slot);
                view.listings.put(slot, listing);
                view.inventory.setItem(slot, shown(listing, id, now));
            }
            if (page > 0) {
                view.inventory.setItem(PREVIOUS, control(Material.ARROW, "Previous page", "Page " + page));
            }
            if ((long) (page + 1) * PAGE_SIZE < result.total()) {
                view.inventory.setItem(NEXT, control(Material.ARROW, "Next page", "Page " + (page + 2)));
            }
            view.inventory.setItem(MINE, control(Material.BOOK, "My listings", "See and cancel what you are selling"));
            view.inventory.setItem(HELP, control(Material.OAK_SIGN, "How to sell",
                    "Hold an item and type /ah sell <price>.", "The server keeps " + trade.settings().feePercent() + "% of each sale.",
                    result.total() + " items for sale"));
            view.inventory.setItem(COLLECT, control(Material.CHEST, "Collect items", "Items you bought and listings that came back"));
            online.openInventory(view.inventory);
        });
    }

    private ItemStack shown(TradeService.Listing listing, UUID viewer, long now) {
        ItemStack item;
        try {
            item = ItemStack.deserializeBytes(listing.item());
        } catch (RuntimeException e) {
            item = new ItemStack(Material.BARRIER);
        }
        boolean own = listing.seller().equals(viewer);
        List<Component> lore = new ArrayList<>();
        List<Component> old = item.lore();
        if (old != null) {
            lore.addAll(old);
        }
        lore.add(Component.empty());
        lore.add(line("Price: ", NamedTextColor.GRAY).append(Component.text(listing.price().display(), NamedTextColor.GOLD)));
        lore.add(line("Seller: ", NamedTextColor.GRAY).append(Component.text(sellerName(listing.seller()), NamedTextColor.WHITE)));
        lore.add(line("Ends in: ", NamedTextColor.GRAY).append(Component.text(timeLeft(listing.expiresAt() - now), NamedTextColor.WHITE)));
        lore.add(own ? line("Your listing: click to cancel", NamedTextColor.RED) : line("Click to buy", NamedTextColor.GREEN));
        item.lore(lore);
        return item;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder(false) instanceof View view)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        int slot = event.getRawSlot();
        TradeService.Listing listing = view.listings.get(slot);
        if (listing != null) {
            player.closeInventory();
            if (listing.seller().equals(player.getUniqueId())) {
                player.sendMessage(Component.text("This is your listing. ", NamedTextColor.YELLOW)
                        .append(button("[Cancel it]", NamedTextColor.RED, "/ah cancel " + listing.id(), "Take it back")));
            } else {
                player.sendMessage(Component.text("Buy " + listing.amount() + " × " + listing.itemName() + " from "
                        + sellerName(listing.seller()) + " for " + listing.price().display() + "? ", NamedTextColor.YELLOW)
                        .append(button("[Buy]", NamedTextColor.GREEN, "/ah buy " + listing.id(),
                                "Pay " + listing.price().display() + " now")));
            }
            return;
        }
        switch (slot) {
            case PREVIOUS -> {
                if (view.page > 0) {
                    open(player, view.page - 1);
                }
            }
            case NEXT -> {
                if ((long) (view.page + 1) * PAGE_SIZE < view.total) {
                    open(player, view.page + 1);
                }
            }
            case MINE -> {
                player.closeInventory();
                mine(player);
            }
            case COLLECT -> {
                player.closeInventory();
                collect(player);
            }
            default -> {
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof View) {
            event.setCancelled(true);
        }
    }

    // ---- buying, cancelling, collecting -------------------------------------------------------

    private void buy(Player player, long listingId) {
        UUID id = player.getUniqueId();
        if (!busy.add(id)) {
            player.sendMessage(Component.text("Your last market action is still being processed.", NamedTextColor.YELLOW));
            return;
        }
        later(trade.buy(id, listingId), id, (result, failure) -> {
            busy.remove(id);
            Player online = plugin.getServer().getPlayer(id);
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING, "/ah buy failed for " + id, failure);
                if (online != null) {
                    online.sendMessage(Component.text("The purchase could not be completed. Nothing was paid.", NamedTextColor.RED));
                }
                return;
            }
            switch (result) {
                case TradeService.BuyResult.Bought bought -> {
                    TradeService.Listing listing = bought.listing();
                    if (online != null) {
                        online.sendMessage(Component.text("Bought " + listing.amount() + " × " + listing.itemName() + " for "
                                + listing.price().display() + ".", NamedTextColor.GREEN));
                    }
                    Player seller = plugin.getServer().getPlayer(listing.seller());
                    if (seller != null) {
                        seller.sendMessage(Component.text("Your " + listing.amount() + " × " + listing.itemName() + " sold for "
                                + listing.price().display() + ". You received " + bought.sellerGot().display() + ".", NamedTextColor.GREEN));
                    }
                    collect(id, false);
                }
                case TradeService.BuyResult.Gone gone -> message(online, "That item is no longer for sale.", NamedTextColor.RED);
                case TradeService.BuyResult.OwnListing own -> message(online,
                        "That is your own listing. /ah cancel " + listingId + " takes it back.", NamedTextColor.YELLOW);
                case TradeService.BuyResult.NotEnoughMoney poor -> message(online,
                        "You need " + poor.price().display() + " to buy that. Check /balance.", NamedTextColor.RED);
                case TradeService.BuyResult.Refused refused -> {
                    plugin.getLogger().warning("/ah buy refused for " + id + ": " + refused.detail());
                    message(online, "The purchase was refused. Nothing was paid.", NamedTextColor.RED);
                }
            }
        });
    }

    private void cancel(Player player, long listingId) {
        UUID id = player.getUniqueId();
        later(trade.cancel(id, listingId), id, (done, failure) -> {
            Player online = plugin.getServer().getPlayer(id);
            if (failure != null || !Boolean.TRUE.equals(done)) {
                message(online, "You have no active listing #" + listingId + ". /ah mine lists yours.", NamedTextColor.RED);
                return;
            }
            message(online, "Listing #" + listingId + " was taken off the market.", NamedTextColor.GREEN);
            collect(id, false);
        });
    }

    private void collect(Player player) {
        collect(player.getUniqueId(), true);
    }

    // Hands over everything waiting; tellEmpty says so when there is nothing.
    private void collect(UUID id, boolean tellEmpty) {
        if (plugin.getServer().getPlayer(id) == null) {
            return;
        }
        later(trade.collect(id), id, (waiting, failure) -> {
            Player online = plugin.getServer().getPlayer(id);
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING, "/ah collect failed for " + id, failure);
                message(online, "Could not collect your items. Please try again.", NamedTextColor.RED);
                return;
            }
            if (waiting.isEmpty()) {
                if (tellEmpty) {
                    message(online, "Nothing is waiting for you.", NamedTextColor.GRAY);
                }
                return;
            }
            List<ItemStack> items = new ArrayList<>();
            for (TradeService.Listing listing : waiting) {
                try {
                    items.add(ItemStack.deserializeBytes(listing.item()));
                } catch (RuntimeException e) {
                    plugin.getLogger().log(Level.SEVERE, "Listing " + listing.id() + " could not be read back for " + id
                            + "; give " + listing.amount() + " × " + listing.itemName() + " by hand", e);
                }
            }
            give(id, items);
            message(online, "You collected " + waiting.size() + (waiting.size() == 1 ? " item." : " items."), NamedTextColor.GREEN);
        });
    }

    private void mine(Player player) {
        UUID id = player.getUniqueId();
        later(trade.activeOf(id), id, (listings, failure) -> {
            Player online = plugin.getServer().getPlayer(id);
            if (online == null) {
                return;
            }
            if (failure != null) {
                online.sendMessage(Component.text("Could not read your listings.", NamedTextColor.RED));
                return;
            }
            if (listings.isEmpty()) {
                online.sendMessage(Component.text("You are not selling anything. ", NamedTextColor.GRAY).append(usage()));
                return;
            }
            long now = System.currentTimeMillis();
            Component text = Component.text("Your listings (" + listings.size() + "/" + trade.settings().maxListings() + "):",
                    NamedTextColor.GOLD);
            for (TradeService.Listing listing : listings) {
                text = text.appendNewline().append(Component.text("#" + listing.id() + " " + listing.amount() + " × "
                                + listing.itemName() + " for " + listing.price().display() + ", ends in "
                                + timeLeft(listing.expiresAt() - now) + " ", NamedTextColor.GRAY))
                        .append(button("[Cancel]", NamedTextColor.RED, "/ah cancel " + listing.id(), "Take it back"));
            }
            online.sendMessage(text);
        });
    }

    // ---- joins and expiry ---------------------------------------------------------------------

    @EventHandler
    void onJoin(PlayerJoinEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        later(trade.waiting(id), id, (count, failure) -> {
            Player online = plugin.getServer().getPlayer(id);
            if (online != null && failure == null && count > 0) {
                online.sendMessage(Component.text(count + (count == 1 ? " item is" : " items are")
                        + " waiting for you at the player market. ", NamedTextColor.GOLD)
                        .append(button("[Collect]", NamedTextColor.GREEN, "/ah collect", "Take them now")));
            }
        });
    }

    /** Returns expired listings to their sellers and tells those online. Run every {@link #EXPIRY_TICKS}. */
    public void expire() {
        trade.expire().whenComplete((sellers, failure) -> {
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING, "Could not expire player market listings", failure);
                return;
            }
            if (sellers.isEmpty()) {
                return;
            }
            runOnMain(() -> {
                for (UUID seller : sellers) {
                    Player online = plugin.getServer().getPlayer(seller);
                    if (online != null) {
                        online.sendMessage(Component.text("A listing of yours ended unsold. ", NamedTextColor.YELLOW)
                                .append(button("[Collect]", NamedTextColor.GREEN, "/ah collect", "Take it back")));
                    }
                }
            });
        });
    }

    // ---- helpers ------------------------------------------------------------------------------

    private void give(UUID id, List<ItemStack> items) {
        Player player = plugin.getServer().getPlayer(id);
        if (player == null) {
            plugin.getLogger().severe("Player market items for " + id + " could not be handed over (offline): " + items);
            return;
        }
        for (ItemStack item : items) {
            Map<Integer, ItemStack> left = player.getInventory().addItem(item);
            left.values().forEach(rest -> player.getWorld().dropItemNaturally(player.getLocation(), rest));
        }
    }

    private <T> void later(CompletableFuture<T> future, UUID id, java.util.function.BiConsumer<T, Throwable> onMain) {
        future.whenComplete((value, failure) -> runOnMain(() -> onMain.accept(value, failure)));
    }

    private void runOnMain(Runnable task) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, task);
        } catch (RuntimeException e) {
            // The plugin is being disabled.
        }
    }

    private static void message(Player player, String text, NamedTextColor color) {
        if (player != null) {
            player.sendMessage(Component.text(text, color));
        }
    }

    static String name(ItemStack item) {
        String name = PlainTextComponentSerializer.plainText().serialize(item.effectiveName()).strip();
        return name.isEmpty() ? item.getType().getKey().getKey().replace('_', ' ') : name;
    }

    private String sellerName(UUID seller) {
        OfflinePlayer player = plugin.getServer().getOfflinePlayer(seller);
        return player.getName() == null ? "someone" : player.getName();
    }

    /** "2 h 5 m", "45 m" or "under a minute". */
    static String timeLeft(long millis) {
        long minutes = Math.max(0, millis / 60_000);
        if (minutes < 1) {
            return "under a minute";
        }
        long hours = minutes / 60;
        return hours > 0 ? hours + " h " + (minutes % 60) + " m" : minutes + " m";
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static ItemStack control(Material material, String title, String... lore) {
        ItemStack item = new ItemStack(material);
        item.editMeta(meta -> {
            meta.displayName(line(title, NamedTextColor.GOLD));
            List<Component> lines = new ArrayList<>();
            for (String text : lore) {
                lines.add(line(text, NamedTextColor.GRAY));
            }
            meta.lore(lines);
        });
        return item;
    }

    private static Component button(String label, NamedTextColor color, String command, String hover) {
        return Component.text(label, color)
                .clickEvent(ClickEvent.runCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text(hover)));
    }

    /** Marks the market's chest so its clicks can be told apart from every other inventory. */
    static final class View implements InventoryHolder {

        private final Inventory inventory;
        private final int page;
        private final int total;
        private final Map<Integer, TradeService.Listing> listings = new ConcurrentHashMap<>();

        View(int page, int total) {
            this.page = page;
            this.total = total;
            this.inventory = org.bukkit.Bukkit.createInventory(this, 54, Component.text("Player market"));
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
