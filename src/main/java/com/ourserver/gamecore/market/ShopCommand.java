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

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * {@code /shop}: a chest menu of basic blocks the server always sells at the same price
 * ({@link ShopPrices}). Left click buys 1, right click 16, shift-click a stack of 64. The money leaves
 * the economy. A purchase is refused before paying if the inventory has no room for it.
 */
public final class ShopCommand implements Listener {

    public static final String NAME = "shop";
    public static final String PERMISSION = "gamecore.shop";
    public static final String DESCRIPTION = "Buys basic blocks from the server at fixed prices";
    static final Reason REASON = Reason.of("shop.buy");
    static final int INFO = 49;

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
                .executes(context -> {
                    if (!(context.getSource().getSender() instanceof Player player)) {
                        context.getSource().getSender().sendMessage(Component.text("Only players can shop.", NamedTextColor.RED));
                        return 0;
                    }
                    if (prices.prices().isEmpty()) {
                        player.sendMessage(Component.text("The server shop is closed.", NamedTextColor.YELLOW));
                        return 0;
                    }
                    open(player);
                    return Command.SINGLE_SUCCESS;
                })
                .build();
    }

    void open(Player player) {
        View view = new View();
        int slot = 0;
        for (Map.Entry<String, Money> entry : prices.prices().entrySet()) {
            Material material = Material.getMaterial(entry.getKey());
            if (material == null || slot >= 45) {
                continue;
            }
            view.stock.put(slot, entry.getKey());
            view.inventory.setItem(slot, shown(material, entry.getValue()));
            slot++;
        }
        ItemStack info = new ItemStack(Material.OAK_SIGN);
        info.editMeta(meta -> {
            meta.displayName(line("Server shop", NamedTextColor.GOLD));
            meta.lore(List.of(line("Left click: buy 1", NamedTextColor.GRAY), line("Right click: buy 16", NamedTextColor.GRAY),
                    line("Shift click: buy 64", NamedTextColor.GRAY), line("Prices never change.", NamedTextColor.DARK_GRAY)));
        });
        view.inventory.setItem(INFO, info);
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
        String name = view.stock.get(event.getRawSlot());
        if (name != null) {
            buy(player, name, amount(event.getClick()));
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
        Money price = prices.prices().get(name);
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

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    /** Marks the shop's chest so its clicks can be told apart from every other inventory. */
    static final class View implements InventoryHolder {

        private final Inventory inventory = org.bukkit.Bukkit.createInventory(this, 54, Component.text("Server shop"));
        private final Map<Integer, String> stock = new ConcurrentHashMap<>();

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
