package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.common.item.CustomItemAppearance;
import com.ourserver.gamecore.common.item.CustomItemDefinition;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemRegistry;
import com.ourserver.gamecore.common.item.CustomItems;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.Reason;
import com.ourserver.gamecore.economy.TransactionId;
import com.ourserver.gamecore.economy.WalletResult;
import com.ourserver.gamecore.economy.WalletService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Level;

/**
 * The Claim Paper item: one new claim of up to 32 × 32 for its first 7 days. A player buys it
 * with coins ({@code /claim paper}), right-clicks it to show the claim outline, and it is used up
 * when the claim is made. The player's own {@link StarterVoucher} works the same way for free, once.
 * Renewing a claim costs coins and needs no paper.
 */
public final class ClaimPaper implements Listener, ClaimTickets {

    public static final CustomItemDefinition DEFINITION = new CustomItemDefinition(
            "claim_paper",
            Material.PAPER,
            1,
            CustomItemAppearance.of(
                    Component.text("Claim Paper", NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false),
                    Component.text("우클릭: 32×32 땅을 7일 동안 Claim", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("7일 뒤에는 /claim renew로 임대료를 내요", NamedTextColor.DARK_GRAY)
                            .decoration(TextDecoration.ITALIC, false))
                    .withEnchantGlint());

    public static final String PRICE_KEY = "claim-paper.price-minor";
    static final Money DEFAULT_PRICE = Money.ofMinor(150_000);
    static final Reason REASON = Reason.of("claim.paper");

    private final Plugin plugin;
    private final CustomItems items;
    private final WalletService wallets;
    private final StarterVoucher vouchers;
    private final ClaimCommand command;
    private final Money price;

    public ClaimPaper(Plugin plugin, CustomItems items, WalletService wallets, StarterVoucher vouchers,
                      ClaimCommand command, Money price) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.items = Objects.requireNonNull(items, "items");
        this.wallets = Objects.requireNonNull(wallets, "wallets");
        this.vouchers = Objects.requireNonNull(vouchers, "vouchers");
        this.command = Objects.requireNonNull(command, "command");
        this.price = Objects.requireNonNull(price, "price");
        command.useTickets(this);
    }

    /** The {@link com.ourserver.gamecore.common.item.CustomItemProvider} for the paper. */
    public static void registerItems(CustomItemRegistry.Builder builder) {
        builder.register(DEFINITION);
    }

    /** The price from {@code claim-paper.price-minor} (minor units; 100 = 1 coin), default 1,500 coins. */
    public static Money price(Function<String, Object> config) {
        Object value = config.apply(PRICE_KEY);
        if (value == null) {
            return DEFAULT_PRICE;
        }
        if (!(value instanceof Integer || value instanceof Long) || ((Number) value).longValue() < 0) {
            throw new IllegalArgumentException(PRICE_KEY + " must be a whole number of minor units, at least 0, got: \""
                    + value + "\"");
        }
        return Money.ofMinor(((Number) value).longValue());
    }

    @Override
    public boolean hasStarterVoucher(Player player) {
        return vouchers.holdsOwn(player);
    }

    @Override
    public boolean hasPaper(Player player) {
        for (ItemStack item : player.getInventory().getContents()) {
            if (isPaper(item)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean takePaper(Player player) {
        ItemStack[] contents = player.getInventory().getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (isPaper(item)) {
                if (item.getAmount() > 1) {
                    item.setAmount(item.getAmount() - 1);
                    player.getInventory().setItem(slot, item);
                } else {
                    player.getInventory().setItem(slot, null);
                }
                return true;
            }
        }
        return false;
    }

    @Override
    public void returnPaper(Player player) {
        Map<Integer, ItemStack> left = player.getInventory().addItem(items.factory().create(DEFINITION));
        left.values().forEach(item -> player.getWorld().dropItemNaturally(player.getLocation(), item));
    }

    @Override
    public void buyPaper(Player player, boolean confirm) {
        if (!confirm) {
            player.sendMessage(offer(price));
            return;
        }
        UUID id = player.getUniqueId();
        wallets.sink(TransactionId.of("claim-paper:" + UUID.randomUUID()), id, price, REASON).whenComplete((result, failure) -> {
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> delivered(id, result, failure));
            } catch (RuntimeException e) {
                plugin.getLogger().severe("Claim Paper for " + id + " was paid but the plugin is disabling; give one by hand");
            }
        });
    }

    /** "A Claim Paper costs P coins" with a buy button. */
    static Component offer(Money price) {
        return Component.text("A Claim Paper claims new land up to 32 × 32 for 7 days; after that you renew it"
                        + " with coins. It costs " + price.format() + " coins.", NamedTextColor.GOLD)
                .appendNewline()
                .append(Component.text("[Buy 1 Claim Paper: " + price.format() + " coins]", NamedTextColor.GREEN)
                        .clickEvent(ClickEvent.runCommand("/claim paper buy"))
                        .hoverEvent(HoverEvent.showText(Component.text("Pay " + price.format() + " coins from your wallet now"))));
    }

    // Main thread. The coins are gone once Applied, so the paper is given even if the inventory is full.
    private void delivered(UUID id, WalletResult result, Throwable failure) {
        Player player = plugin.getServer().getPlayer(id);
        if (failure != null) {
            plugin.getLogger().log(Level.WARNING, "Claim Paper purchase failed for " + id, failure);
            if (player != null) {
                player.sendMessage(Component.text("Could not buy a Claim Paper. Please try again.", NamedTextColor.RED));
            }
            return;
        }
        switch (result) {
            case WalletResult.Applied applied -> {
                if (player == null) {
                    plugin.getLogger().warning("Claim Paper for " + id + " was paid while they left; give one by hand");
                    return;
                }
                Map<Integer, ItemStack> left = player.getInventory().addItem(items.factory().create(DEFINITION));
                left.values().forEach(item -> player.getWorld().dropItemNaturally(player.getLocation(), item));
                player.sendMessage(Component.text("You bought a Claim Paper for " + price.format()
                        + " coins. Right-click it to choose your land.", NamedTextColor.GREEN));
            }
            case WalletResult.AlreadyApplied already -> {
                // A fresh transaction ID each time; this cannot happen.
            }
            case WalletResult.Rejected rejected -> {
                if (player != null) {
                    player.sendMessage(Component.text("Not bought: you need " + price.format() + " coins.",
                            NamedTextColor.RED));
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    void onUse(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        if (!isPaper(event.getItem())) {
            return;
        }
        event.setCancelled(true);
        command.usePaper(event.getPlayer());
    }

    // Paper is a crafting ingredient (books, maps); a Claim Paper must not be used up that way.
    @EventHandler(priority = EventPriority.LOW)
    void onPrepareCraft(PrepareItemCraftEvent event) {
        for (ItemStack item : event.getInventory().getMatrix()) {
            if (isPaper(item)) {
                event.getInventory().setResult(null);
                return;
            }
        }
    }

    private boolean isPaper(ItemStack item) {
        return item != null && !item.isEmpty() && items.identifier().identify(item) instanceof CustomItemIdentification.Valid valid
                && valid.definition().equals(DEFINITION);
    }
}
