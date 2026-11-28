package com.ourserver.gamecore.market;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.Reason;
import com.ourserver.gamecore.economy.TransactionId;
import com.ourserver.gamecore.economy.WalletResult;
import com.ourserver.gamecore.economy.WalletService;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * {@code /shop}: the server shop, apart from the player market. It opens on a choice of the
 * building shop and the factory shop ({@link ShopPrices.Category}); {@code /shop build} and
 * {@code /shop factory} go straight to one. In a shop, left click buys 1, right click 16 and
 * shift-click a stack of 64. The money leaves the economy. A purchase is refused before paying if
 * the inventory has no room for it.
 */
public final class ShopCommand implements Listener {

    public static final String NAME = "shop";
    public static final String PERMISSION = "gamecore.shop";
    public static final String DESCRIPTION = "Buys basic and factory blocks from the server at fixed prices";
    static final Reason REASON = Reason.of("shop.buy");
    static final int PAGE_SIZE = 45;
    static final int BACK = 45;
    static final int PREVIOUS = 48;
    static final int INFO = 49;
    static final int NEXT = 50;
    static final int BUILDING_SLOT = 11;
    static final int FACTORY_SLOT = 15;

    private final Plugin plugin;
    private final WalletService wallets;
    private final ShopPrices prices;
    private final Set<UUID> busy = ConcurrentHashMap.newKeySet();

    public ShopCommand(Plugin plugin, WalletService wallets, ShopPrices prices) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.wallets = Objects.requireNonNull(wallets, "wallets");
        this.prices = Objects.requireNonNull(prices, "prices");
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> run(context.getSource().getSender(), this::openMenu))
                .then(Commands.literal("build").executes(context -> run(context.getSource().getSender(),
                        player -> open(player, ShopPrices.Category.BUILDING, 0))))
                .then(Commands.literal("factory").executes(context -> run(context.getSource().getSender(),
                        player -> open(player, ShopPrices.Category.FACTORY, 0))))
                .build();
    }

    private int run(CommandSender sender, Consumer<Player> action) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Component.text("Only players can shop.", NamedTextColor.RED));
            return 0;
        }
        if (prices.isEmpty()) {
            player.sendMessage(Component.text("The server shop is closed.", NamedTextColor.YELLOW));
            return 0;
        }
        action.accept(player);
        return Command.SINGLE_SUCCESS;
    }

    void openMenu(Player player) {
        View view = new View(null, 0, 27, "Server shop");
        view.inventory.setItem(BUILDING_SLOT, menuItem(ShopPrices.Category.BUILDING));
        view.inventory.setItem(FACTORY_SLOT, menuItem(ShopPrices.Category.FACTORY));
        player.openInventory(view.inventory);
    }

    private ItemStack menuItem(ShopPrices.Category category) {
        ItemStack item = new ItemStack(Material.valueOf(category.icon()));
        item.editMeta(meta -> {
            meta.displayName(line(category.title(), NamedTextColor.GOLD));
            meta.lore(List.of(line(category.blurb(), NamedTextColor.GRAY),
                    line(prices.prices(category).size() + " items. Click to open.", NamedTextColor.DARK_GRAY)));
        });
        return item;
    }

    void open(Player player, ShopPrices.Category category, int page) {
        List<Map.Entry<String, Money>> stock = new ArrayList<>(prices.prices(category).entrySet());
        int pages = Math.max(1, (stock.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int shown = Math.max(0, Math.min(page, pages - 1));
        View view = new View(category, shown, 54, category.title() + (pages > 1 ? " (" + (shown + 1) + "/" + pages + ")" : ""));
        int slot = 0;
        for (int i = shown * PAGE_SIZE; i < stock.size() && slot < PAGE_SIZE; i++) {
            Material material = Material.getMaterial(stock.get(i).getKey());
            if (material == null) {
                continue;
            }
            view.stock.put(slot, stock.get(i).getKey());
            view.inventory.setItem(slot, shown(material, stock.get(i).getValue()));
            slot++;
        }
        view.inventory.setItem(BACK, control(Material.OAK_DOOR, "Back to the shops"));
        if (shown > 0) {
            view.inventory.setItem(PREVIOUS, control(Material.ARROW, "Previous page"));
        }
        if (shown < pages - 1) {
            view.inventory.setItem(NEXT, control(Material.ARROW, "Next page"));
        }
        view.inventory.setItem(INFO, control(Material.OAK_SIGN, category.title(), "Left click: buy 1", "Right click: buy 16",
                "Shift click: buy 64", "Prices never change."));
        player.openInventory(view.inventory);
    }

    private static ItemStack shown(Material material, Money price) {
        ItemStack item = new ItemStack(material);
        item.editMeta(meta -> meta.lore(List.of(
                line("1 for " + price.display(), NamedTextColor.GOLD),
                line("16 for " + times(price, 16).display() + ", 64 for " + times(price, 64).display(), NamedTextColor.GRAY),
                line("Left 1, right 16, shift 64", NamedTextColor.DARK_GRAY))));
        return item;
    }

    /** How many items a click buys: shift 64, right 16, otherwise 1. */
    static int amount(ClickType click) {
        if (click.isShiftClick()) {
            return 64;
        }
        return click.isRightClick() ? 16 : 1;
    }

    static Money times(Money price, int amount) {
        return Money.ofMinor(Math.multiplyExact(price.minor(), amount));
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
        if (view.category == null) {
            if (slot == BUILDING_SLOT) {
                open(player, ShopPrices.Category.BUILDING, 0);
            } else if (slot == FACTORY_SLOT) {
                open(player, ShopPrices.Category.FACTORY, 0);
            }
            return;
        }
        String name = view.stock.get(slot);
        if (name != null) {
            buy(player, name, amount(event.getClick()));
            return;
        }
        switch (slot) {
            case BACK -> openMenu(player);
            case PREVIOUS -> open(player, view.category, view.page - 1);
            case NEXT -> open(player, view.category, view.page + 1);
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

    private void buy(Player player, String name, int amount) {
        Material material = Material.getMaterial(name);
        Money price = prices.price(name);
        if (material == null || price == null) {
            return;
        }
        if (room(player.getInventory(), material) < amount) {
            player.sendMessage(Component.text("Your inventory has no room for " + amount + " more.", NamedTextColor.RED));
            return;
        }
        UUID id = player.getUniqueId();
        if (!busy.add(id)) {
            return;
        }
        Money cost = times(price, amount);
        wallets.sink(TransactionId.of("shop:" + UUID.randomUUID()), id, cost, REASON).whenComplete((result, failure) -> {
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    busy.remove(id);
                    Player online = plugin.getServer().getPlayer(id);
                    if (failure != null) {
                        plugin.getLogger().log(Level.WARNING, "/shop purchase failed for " + id, failure);
                        if (online != null) {
                            online.sendMessage(Component.text("The purchase failed. Nothing was paid.", NamedTextColor.RED));
                        }
                        return;
                    }
                    if (result instanceof WalletResult.Applied) {
                        if (online == null) {
                            plugin.getLogger().severe("/shop: " + id + " paid " + cost.display() + " for " + amount + " "
                                    + name + " but left; give them by hand");
                            return;
                        }
                        Map<Integer, ItemStack> left = online.getInventory().addItem(new ItemStack(material, amount));
                        left.values().forEach(rest -> online.getWorld().dropItemNaturally(online.getLocation(), rest));
                        online.sendMessage(Component.text("Bought " + amount + " " + material.getKey().getKey().replace('_', ' ')
                                + " for " + cost.display() + ".", NamedTextColor.GREEN));
                    } else if (online != null) {
                        online.sendMessage(Component.text("You need " + cost.display() + " for that. Check /balance.", NamedTextColor.RED));
                    }
                });
            } catch (RuntimeException e) {
                busy.remove(id);
            }
        });
    }

    // How many of this material fit in the storage slots now.
    static int room(PlayerInventory inventory, Material material) {
        int max = material.getMaxStackSize();
        int room = 0;
        for (ItemStack item : inventory.getStorageContents()) {
            if (item == null || item.isEmpty()) {
                room += max;
            } else if (item.getType() == material && item.isSimilar(new ItemStack(material))) {
                room += Math.max(0, max - item.getAmount());
            }
        }
        return room;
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

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    /** Marks the shop's chests so their clicks can be told apart; no category means the shop choice. */
    static final class View implements InventoryHolder {

        private final Inventory inventory;
        private final ShopPrices.Category category;
        private final int page;
        private final Map<Integer, String> stock = new ConcurrentHashMap<>();

        View(ShopPrices.Category category, int page, int size, String title) {
            this.category = category;
            this.page = page;
            this.inventory = org.bukkit.Bukkit.createInventory(this, size, Component.text(title));
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
