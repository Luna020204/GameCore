package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.claims.ActiveClaim;
import com.ourserver.gamecore.claims.ClaimAction;
import com.ourserver.gamecore.claims.ClaimIndex;
import com.ourserver.gamecore.claims.ClaimPolicies;
import com.ourserver.gamecore.common.item.CustomItemFactory;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import com.ourserver.gamecore.identity.permission.PermissionContext;
import com.ourserver.gamecore.identity.permission.PermissionDecision;
import com.ourserver.gamecore.identity.permission.PermissionService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Crafter;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The Paper side of the Crafter Control menu. Every action reads the block, its persistent data,
 * the claim and the player's rights again; a menu only says which Crafter it is about.
 *
 * <p>"Open Crafter" opens the Crafter's own window: {@code openInventory} with the live block's
 * inventory. In Paper 26.3-205 that calls {@code player.openMenu(blockEntity)}, which is exactly
 * what vanilla's {@code CrafterBlock#useWithoutItem} does, so it is the real {@code CrafterMenu}
 * on the real block entity: its slots, the slot locks, hoppers and the lock check all stay vanilla.
 */
final class CrafterControlActions implements CrafterControlListener.Actions {

    private static final TextColor GREY = NamedTextColor.GRAY;

    private final Plugin plugin;
    private final CrafterBlocks blocks;
    private final ClaimIndex claims;
    private final PermissionService permissions;
    private final CondensedRecipe recipe;
    private final CustomItemIdentifier identifier;
    private final CustomItemFactory factory;
    private final CrafterMenus menus;

    CrafterControlActions(Plugin plugin, CrafterBlocks blocks, ClaimIndex claims, PermissionService permissions,
                          CondensedRecipe recipe, CustomItemIdentifier identifier, CustomItemFactory factory,
                          CrafterMenus menus) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.permissions = Objects.requireNonNull(permissions, "permissions");
        this.recipe = Objects.requireNonNull(recipe, "recipe");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
        this.factory = Objects.requireNonNull(factory, "factory");
        this.menus = Objects.requireNonNull(menus, "menus");
    }

    @Override
    public void open(Player player, Block block) {
        if (!(block.getState(false) instanceof Crafter crafter)) {
            return;
        }
        CrafterCraftQueue.Position at = position(block);
        CrafterControlMenu menu = new CrafterControlMenu(at, player.getUniqueId(),
                holder -> plugin.getServer().createInventory(holder, CrafterControl.SIZE, Component.text(CrafterControl.TITLE)));
        render(menu, player, block, crafter);
        if (player.openInventory(menu.getInventory()) != null
                && player.getOpenInventory().getTopInventory() == menu.getInventory()) {
            menus.opened(menu);
        }
    }

    @Override
    public void toggle(Player player, CrafterControlMenu menu) {
        Block block = usable(player, menu);
        if (block == null || !(block.getState(false) instanceof Crafter crafter)) {
            return;
        }
        PersistentDataContainer data = crafter.getPersistentDataContainer();
        Optional<ActiveClaim> claim = claimAt(block);
        CrafterControl.Toggle toggle = CrafterControl.toggle(
                CrafterCompression.mayUse(claim, player.getUniqueId(), player.hasPermission(CrafterCommand.ADMIN_PERMISSION)),
                blocks.pending(data), claim.isPresent(), blocks.modeStored(data));
        switch (toggle) {
            case TURN_ON -> say(player, blocks.turnOn(block, claim.orElseThrow().claim().claimId())
                    ? Component.text("Compression Mode on. This Crafter now only makes Condensed Bone Meal.", NamedTextColor.GREEN)
                    : Component.text("Could not save the change. Try again.", NamedTextColor.RED));
            case TURN_OFF -> say(player, blocks.turnOff(block)
                    ? Component.text("Compression Mode off. This Crafter crafts vanilla recipes again.", NamedTextColor.YELLOW)
                    : Component.text("Could not save the change. Try again.", NamedTextColor.RED));
            case DENIED -> say(player, Component.text(
                    "Only the claim owner, a manager or an admin can change Compression Mode.", NamedTextColor.RED));
            case PENDING -> say(player, Component.text(
                    "This Crafter has an unconfirmed craft. An admin must resolve it first.", NamedTextColor.RED));
            case NO_CLAIM -> say(player, Component.text(
                    "Compression Mode only works on a Crafter inside an active claim.", NamedTextColor.RED));
        }
        refreshAt(menu.crafter());
    }

    @Override
    public void openCrafter(Player player, CrafterControlMenu menu) {
        UUID playerId = player.getUniqueId();
        // Not inside the click: the menu closes as the Crafter opens.
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            Player online = plugin.getServer().getPlayer(playerId);
            if (online == null || CrafterControlListener.menuOf(online.getOpenInventory().getTopInventory()) != menu) {
                return; // closed it meanwhile
            }
            Block block = usable(online, menu);
            if (block == null) {
                return;
            }
            if (!mayOpen(online, block)) {
                online.closeInventory();
                say(online, Component.text("This land is claimed. You can't do that here.", NamedTextColor.RED));
                return;
            }
            if (block.getState(false) instanceof Crafter crafter) {
                online.openInventory(crafter.getInventory()); // the live block entity: vanilla's own window
            }
        });
    }

    @Override
    public void closeAt(CrafterCraftQueue.Position crafter) {
        for (CrafterControlMenu menu : menus.at(crafter)) {
            close(menu, "The Crafter is gone.");
        }
    }

    @Override
    public void closeInChunk(UUID world, int chunkX, int chunkZ) {
        for (CrafterControlMenu menu : menus.inChunk(world, chunkX, chunkZ)) {
            close(menu, null);
        }
    }

    /** Every open menu: closed when its Crafter is gone or out of reach, else shown afresh. */
    void refreshAll() {
        for (CrafterControlMenu menu : menus.all()) {
            Player player = plugin.getServer().getPlayer(menu.viewer());
            if (player == null || CrafterControlListener.menuOf(player.getOpenInventory().getTopInventory()) != menu) {
                menus.closed(menu);
                continue;
            }
            Block block = usable(player, menu);
            if (block != null && block.getState(false) instanceof Crafter crafter) {
                render(menu, player, block, crafter);
            }
        }
    }

    /** Closes every menu, so none is left open without its listener. */
    void closeAll() {
        for (CrafterControlMenu menu : menus.all()) {
            close(menu, null);
        }
    }

    private void refreshAt(CrafterCraftQueue.Position at) {
        for (CrafterControlMenu menu : menus.at(at)) {
            Player player = plugin.getServer().getPlayer(menu.viewer());
            if (player == null) {
                menus.closed(menu);
                continue;
            }
            Block block = usable(player, menu);
            if (block != null && block.getState(false) instanceof Crafter crafter) {
                render(menu, player, block, crafter);
            }
        }
    }

    /** The menu's Crafter if it still stands, loaded, within reach of the player; otherwise closes the menu. */
    private Block usable(Player player, CrafterControlMenu menu) {
        CrafterCraftQueue.Position at = menu.crafter();
        World world = plugin.getServer().getWorld(at.world());
        if (world == null || !world.isChunkLoaded(at.x() >> 4, at.z() >> 4)) {
            close(menu, null);
            return null;
        }
        Block block = world.getBlockAt(at.x(), at.y(), at.z());
        if (block.getType() != Material.CRAFTER || !(block.getState(false) instanceof Crafter)) {
            close(menu, "The Crafter is gone.");
            return null;
        }
        Location centre = block.getLocation().add(0.5, 0.5, 0.5);
        if (!player.getWorld().equals(world)
                || player.getLocation().distanceSquared(centre) > CrafterControl.REACH * CrafterControl.REACH) {
            close(menu, "You are too far from the Crafter.");
            return null;
        }
        return block;
    }

    private void close(CrafterControlMenu menu, String reason) {
        menus.closed(menu);
        for (HumanEntity viewer : new ArrayList<>(menu.getInventory().getViewers())) {
            viewer.closeInventory();
            if (reason != null) {
                viewer.sendMessage(Component.text(reason, NamedTextColor.YELLOW));
            }
        }
    }

    // The same check as claim protection's for opening a container (ClaimProtectionListener).
    private boolean mayOpen(Player player, Block block) {
        Optional<ActiveClaim> claim = claimAt(block);
        if (claim.isEmpty()) {
            return true;
        }
        try {
            PermissionDecision decision = permissions.check(ClaimAction.OPEN_CONTAINER, new PermissionContext(
                    player.getUniqueId(), new ClaimPolicies.Target(claim.get(), System.currentTimeMillis())));
            return decision instanceof PermissionDecision.Allow;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private Optional<ActiveClaim> claimAt(Block block) {
        return claims.at(block.getWorld().getUID(), block.getX(), block.getZ(), System.currentTimeMillis());
    }

    // --- drawing

    private void render(CrafterControlMenu menu, Player player, Block block, Crafter crafter) {
        CrafterControl.Snapshot snapshot = snapshot(player, block, crafter);
        Inventory inventory = menu.getInventory();
        ItemStack filler = item(Material.GRAY_STAINED_GLASS_PANE, Component.text(" "), List.of());
        for (int slot = 0; slot < CrafterControl.SIZE; slot++) {
            inventory.setItem(slot, filler);
        }
        inventory.setItem(CrafterControl.TOGGLE_SLOT, item(snapshot.modeStored() ? Material.LIME_DYE : Material.GRAY_DYE,
                Component.text(CrafterControl.toggleName(snapshot),
                        snapshot.modeStored() ? NamedTextColor.GREEN : NamedTextColor.GRAY),
                CrafterControl.toggleLore(snapshot)));
        inventory.setItem(CrafterControl.STATUS_SLOT, item(snapshot.pending() ? Material.BARRIER : Material.BOOK,
                Component.text("Compression Status", snapshot.pending() ? NamedTextColor.RED : NamedTextColor.GOLD),
                CrafterControl.statusLore(snapshot)));
        inventory.setItem(CrafterControl.OPEN_SLOT, item(Material.CRAFTER,
                Component.text("Open Crafter", NamedTextColor.AQUA),
                List.of("Opens this Crafter's own 3x3 grid.", "Hoppers and redstone work as usual.")));
    }

    private CrafterControl.Snapshot snapshot(Player player, Block block, Crafter crafter) {
        PersistentDataContainer data = crafter.getPersistentDataContainer();
        Optional<ActiveClaim> claim = claimAt(block);
        List<MatrixSlot> slots = CrafterBlocks.slots(crafter.getInventory().getContents(), identifier);
        Optional<String> record = blocks.pendingRecord(data);
        CrafterBlocks.Target target = CrafterBlocks.target(block);
        CrafterControl.OutputState output = switch (target) {
            case CrafterBlocks.Target.Store store ->
                    CrafterBlocks.hasRoom(store.inventory(), factory.create(recipe.result()))
                            ? CrafterControl.OutputState.ROOM : CrafterControl.OutputState.FULL;
            case CrafterBlocks.Target.Drop ignored -> CrafterControl.OutputState.ROOM;
            case CrafterBlocks.Target.Blocked ignored -> CrafterControl.OutputState.BLOCKED;
        };
        return new CrafterControl.Snapshot(blocks.modeStored(data), claim.isPresent(),
                CrafterCompression.claimApplies(blocks.boundClaim(data), claim.map(active -> active.claim().claimId())),
                record.isPresent(), record.map(CrafterCompression::shortCraftId).orElse(""),
                CrafterCompression.rawTotal(recipe, slots), recipe.variant().tier().inputAmount(),
                recipe.match(slots).matched(), output, target.describe(),
                CrafterCompression.mayUse(claim, player.getUniqueId(), player.hasPermission(CrafterCommand.ADMIN_PERMISSION)));
    }

    private static ItemStack item(Material material, Component name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        item.editMeta(meta -> {
            meta.displayName(name.decoration(TextDecoration.ITALIC, false));
            meta.lore(lore.stream()
                    .map(line -> (Component) Component.text(line, GREY).decoration(TextDecoration.ITALIC, false))
                    .toList());
        });
        return item;
    }

    private static void say(Player player, Component message) {
        player.sendMessage(message);
    }

    private static CrafterCraftQueue.Position position(Block block) {
        return new CrafterCraftQueue.Position(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }
}
