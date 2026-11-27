package com.ourserver.gamecore.command;

import com.ourserver.gamecore.economy.MarketBoard;
import com.ourserver.gamecore.economy.MarketPrice;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.MarketResource;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.logging.Level;

/**
 * The {@code /market} chest view (GDD 3.4 proposal): one item per resource the server buys, with
 * its price, trend arrow and 24-hour change. Read-only: every click and drag inside it is cancelled.
 * While open it refreshes every 5 minutes; closing it stops the refresh.
 */
final class MarketMenu implements Listener {

    static final int SIZE = 9;
    static final long REFRESH_TICKS = 5 * 60 * 20L;
    static final Component TITLE = Component.text("Server buy prices");

    private final MarketBoard board;
    private final Plugin plugin;

    MarketMenu(MarketBoard board, Plugin plugin) {
        this.board = Objects.requireNonNull(board, "board");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    /** Opens the menu with the given prices; must run on the main thread. */
    void open(Player player, List<MarketPrice> prices) {
        View view = new View(player.getUniqueId());
        view.inventory.setContents(contents(prices));
        player.openInventory(view.inventory);
        view.refresh = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> refresh(view),
                REFRESH_TICKS, REFRESH_TICKS);
    }

    private void refresh(View view) {
        board.prices().whenComplete((prices, failure) -> {
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (failure != null) {
                        plugin.getLogger().log(Level.WARNING, "Could not refresh the market menu", failure);
                    } else if (!view.closed) {
                        view.inventory.setContents(contents(prices));
                    }
                });
            } catch (RuntimeException e) {
                // The plugin is disabling.
            }
        });
    }

    /** The menu's items: one per price, in board order, the rest empty. */
    static ItemStack[] contents(List<MarketPrice> prices) {
        ItemStack[] items = new ItemStack[SIZE];
        for (int i = 0; i < Math.min(prices.size(), SIZE); i++) {
            items[i] = item(prices.get(i));
        }
        return items;
    }

    static ItemStack item(MarketPrice price) {
        ItemStack item = new ItemStack(material(price.resource()));
        item.editMeta(meta -> {
            meta.displayName(Component.text(capitalize(SellCommand.displayName(price.resource())), NamedTextColor.GOLD)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(lore(price));
        });
        return item;
    }

    static List<Component> lore(MarketPrice price) {
        List<Component> lore = new ArrayList<>();
        lore.add(plain(Component.text("Price: ", NamedTextColor.GRAY)
                .append(Component.text(Money.displayRate(price.priceNow()) + " per item", NamedTextColor.WHITE))));
        Component trend = switch (price.trend()) {
            case UP -> Component.text("▲ ", NamedTextColor.GREEN);
            case DOWN -> Component.text("▼ ", NamedTextColor.RED);
            case STEADY -> Component.text("- ", NamedTextColor.GRAY);
            case UNKNOWN -> Component.empty();
        };
        lore.add(plain(Component.text("24h: ", NamedTextColor.GRAY).append(trend)
                .append(Component.text(MarketCommand.changeText(price), NamedTextColor.WHITE))));
        lore.add(plain(Component.text(MarketCommand.PAYOUT_NOTE, NamedTextColor.DARK_GRAY)));
        lore.add(plain(Component.text("Refreshes every 5 minutes while open.", NamedTextColor.DARK_GRAY)));
        return lore;
    }

    static Material material(MarketResource resource) {
        if (resource.equals(MarketResource.IRON)) {
            return Material.IRON_INGOT;
        }
        if (resource.equals(MarketResource.GOLD)) {
            return Material.GOLD_INGOT;
        }
        if (resource.equals(MarketResource.BONE_MEAL)) {
            return Material.BONE_MEAL;
        }
        Material block = Material.matchMaterial(resource.code());
        return block == null ? Material.BARRIER : block;
    }

    private static Component plain(Component line) {
        return line.decoration(TextDecoration.ITALIC, false);
    }

    private static String capitalize(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onClick(InventoryClickEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof View) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof View) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder(false) instanceof View view) {
            view.closed = true;
            if (view.refresh != null) {
                view.refresh.cancel();
            }
        }
    }

    /** Marks the menu's inventory so its events can be told apart from every other chest. */
    static final class View implements InventoryHolder {

        private final Inventory inventory;
        private BukkitTask refresh;
        private boolean closed;

        View(java.util.UUID viewer) {
            Objects.requireNonNull(viewer, "viewer");
            this.inventory = org.bukkit.Bukkit.createInventory(this, SIZE, TITLE);
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
