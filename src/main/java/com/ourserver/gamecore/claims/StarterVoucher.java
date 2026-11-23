package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.common.item.CustomItemAppearance;
import com.ourserver.gamecore.common.item.CustomItemDefinition;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemRegistry;
import com.ourserver.gamecore.common.item.CustomItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;

/**
 * The Starter Claim Voucher item (GDD 2.3 "무료 Starter Claim Voucher 1회/계정"): a paper a player
 * gets once while their free starter claim is unused. It works like a free {@link ClaimPaper}:
 * right-clicking it claims the current selection, or, with none, shows a 32 × 32 outline that
 * follows the player until they pick a spot.
 *
 * <p>The voucher only makes the starter claim easy to find; the database still allows one starter
 * claim per account, so a copied or traded voucher grants nothing more. Each voucher names its
 * owner and works only for them. When the starter claim is used by any route, the owner's vouchers
 * are taken away.
 */
public final class StarterVoucher implements Listener {

    public static final CustomItemDefinition DEFINITION = new CustomItemDefinition(
            "starter_claim_voucher",
            Material.PAPER,
            1,
            CustomItemAppearance.of(
                    Component.text("Starter Claim Voucher", NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false),
                    Component.text("우클릭: 무료 Claim (최대 1,024블록, 7일)", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("범위를 안 골랐으면 32×32 가이드가 따라다녀요", NamedTextColor.DARK_GRAY)
                            .decoration(TextDecoration.ITALIC, false))
                    .withEnchantGlint());

    /** Half the side of the area proposed when nothing is selected: 32 × 32 = the starter maximum. */
    static final int HALF_SIDE = 16;

    private final Plugin plugin;
    private final CustomItems items;
    private final ClaimService claims;
    private final ClaimCommand command;
    private final NamespacedKey ownerKey;
    private final NamespacedKey givenKey;

    public StarterVoucher(Plugin plugin, CustomItems items, ClaimService claims, ClaimCommand command) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.items = Objects.requireNonNull(items, "items");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.command = Objects.requireNonNull(command, "command");
        this.ownerKey = new NamespacedKey(plugin, "voucher_owner");
        this.givenKey = new NamespacedKey(plugin, "starter_voucher_given");
        command.onStarterUsed(this::takeVouchers);
    }

    /** The {@link com.ourserver.gamecore.common.item.CustomItemProvider} for the voucher. */
    public static void registerItems(CustomItemRegistry.Builder builder) {
        builder.register(DEFINITION);
    }

    /** The area proposed around a player who uses the voucher with nothing selected. */
    static ClaimArea around(UUID world, int x, int z) {
        return ClaimCommand.square(world, x, z, 2 * HALF_SIDE);
    }

    @EventHandler
    void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (player.getPersistentDataContainer().has(givenKey)) {
            return;
        }
        UUID id = player.getUniqueId();
        claims.starterUsed(id).whenComplete((used, failure) -> {
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> give(id, used, failure));
            } catch (RuntimeException e) {
                // The plugin is disabling.
            }
        });
    }

    private void give(UUID id, Boolean used, Throwable failure) {
        Player player = plugin.getServer().getPlayer(id);
        if (player == null) {
            return;
        }
        if (failure != null) {
            plugin.getLogger().log(Level.WARNING, "Could not check the starter claim of " + id + "; no voucher given now", failure);
            return;
        }
        player.getPersistentDataContainer().set(givenKey, PersistentDataType.BYTE, (byte) 1);
        if (Boolean.TRUE.equals(used)) {
            return;
        }
        ItemStack voucher = items.factory().create(DEFINITION);
        voucher.editMeta(meta -> meta.getPersistentDataContainer().set(ownerKey, PersistentDataType.STRING, id.toString()));
        Map<Integer, ItemStack> left = player.getInventory().addItem(voucher);
        left.values().forEach(item -> player.getWorld().dropItemNaturally(player.getLocation(), item));
        player.sendMessage(Component.text("You got a Starter Claim Voucher. Right-click it to claim free land.",
                NamedTextColor.GOLD));
    }

    @EventHandler(priority = EventPriority.LOW)
    void onUse(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        ItemStack item = event.getItem();
        if (!isVoucher(item)) {
            return;
        }
        event.setCancelled(true);
        Player player = event.getPlayer();
        String owner = item.getItemMeta().getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        if (!player.getUniqueId().toString().equals(owner)) {
            player.sendMessage(Component.text("This voucher belongs to someone else.", NamedTextColor.RED));
            return;
        }
        command.useVoucher(player);
    }

    // Paper is a crafting ingredient (books, maps); a voucher must not be used up that way.
    @EventHandler(priority = EventPriority.LOW)
    void onPrepareCraft(PrepareItemCraftEvent event) {
        for (ItemStack item : event.getInventory().getMatrix()) {
            if (isVoucher(item)) {
                event.getInventory().setResult(null);
                return;
            }
        }
    }

    /** Whether the player carries a voucher made out to them. */
    boolean holdsOwn(Player player) {
        String id = player.getUniqueId().toString();
        for (ItemStack item : player.getInventory().getContents()) {
            if (isVoucher(item) && id.equals(item.getItemMeta().getPersistentDataContainer()
                    .get(ownerKey, PersistentDataType.STRING))) {
                return true;
            }
        }
        return false;
    }

    private boolean isVoucher(ItemStack item) {
        return item != null && !item.isEmpty() && items.identifier().identify(item) instanceof CustomItemIdentification.Valid valid
                && valid.definition().equals(DEFINITION);
    }

    // The starter claim was used: the owner's vouchers have nothing left to give.
    private void takeVouchers(UUID id) {
        Player player = plugin.getServer().getPlayer(id);
        if (player == null) {
            return;
        }
        ItemStack[] contents = player.getInventory().getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            if (isVoucher(contents[slot])) {
                player.getInventory().setItem(slot, null);
            }
        }
    }
}
