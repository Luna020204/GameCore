package com.ourserver.gamecore.quarry;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItems;
import com.ourserver.gamecore.compression.CondensedTools;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.BoundingBox;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/**
 * The quarry: a world of solid stone ({@link QuarryGenerator}) entered with {@code /quarry}.
 *
 * <ul>
 *   <li>Crafting a Condensed Iron Pickaxe unlocks the quarry for good; {@code /quarry} then takes the
 *       player there and {@code /quarry leave} brings them back to where they were.</li>
 *   <li>Only stone can be mined, and only with a condensed pickaxe. Stone drops nothing itself but
 *       rolls for a gem ({@link QuarrySettings#roll}). Mined stone grows back after a while.</li>
 *   <li>Nothing can be placed and nobody can claim land or set a home there.</li>
 * </ul>
 */
public final class QuarryModule implements Listener {

    public static final String WORLD_NAME = "quarry";
    public static final String NAME = "quarry";
    public static final String PERMISSION = "gamecore.quarry";
    public static final String DESCRIPTION = "Goes to the quarry, where condensed pickaxes mine gems";
    static final String UNLOCKING_PICKAXE = "condensed_iron_pickaxe";

    private final Plugin plugin;
    private final CustomItems items;
    private final QuarrySettings settings;
    private final NamespacedKey accessKey;
    private final NamespacedKey returnKey;
    // Main thread only: mined stone, by block, and when it grows back.
    private final Map<Long, Pending> regrowing = new HashMap<>();
    private World world;
    private BukkitTask regrowTask;

    private record Pending(int x, int y, int z, long dueAt) {
    }

    public QuarryModule(Plugin plugin, CustomItems items, QuarrySettings settings) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.items = Objects.requireNonNull(items, "items");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.accessKey = new NamespacedKey(plugin, "quarry_access");
        this.returnKey = new NamespacedKey(plugin, "quarry_return");
    }

    /** Loads (or makes) the quarry world and starts the regrowth timer. Main thread, on enable. */
    public void enable() {
        world = new WorldCreator(WORLD_NAME).generator(new QuarryGenerator()).createWorld();
        if (world == null) {
            throw new IllegalStateException("The quarry world could not be created");
        }
        world.setGameRule(GameRules.SPAWN_MOBS, false);
        world.setGameRule(GameRules.SPAWN_MONSTERS, false);
        world.setGameRule(GameRules.ADVANCE_TIME, false);
        world.setGameRule(GameRules.ADVANCE_WEATHER, false);
        world.setTime(6000);
        world.setStorm(false);
        world.getWorldBorder().setCenter(0.5, 0.5);
        world.getWorldBorder().setSize(settings.size());
        world.setSpawnLocation(0, QuarryGenerator.TOP + 1, 0);
        regrowTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::regrowDue, 20L, 20L);
        plugin.getLogger().info("Quarry world ready: " + settings.size() + " blocks across, stone regrows after "
                + settings.regrow().toSeconds() + " s");
    }

    /** Puts every mined stone back at once, so no hole outlives a restart. Main thread, on disable. */
    public void stop() {
        if (regrowTask != null) {
            regrowTask.cancel();
        }
        if (world != null) {
            regrowing.values().forEach(pending -> world.getBlockAt(pending.x, pending.y, pending.z).setType(Material.STONE, false));
        }
        regrowing.clear();
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> withPlayer(context.getSource(), this::enter))
                .then(Commands.literal("leave").executes(context -> withPlayer(context.getSource(), this::leave)))
                .build();
    }

    private int withPlayer(CommandSourceStack source, Consumer<Player> action) {
        if (!(source.getSender() instanceof Player player)) {
            source.getSender().sendMessage(Component.text("Only players can go to the quarry.", NamedTextColor.RED));
            return 0;
        }
        action.accept(player);
        return Command.SINGLE_SUCCESS;
    }

    /** Whether a player has unlocked the quarry. */
    public boolean hasAccess(Player player) {
        return player.getPersistentDataContainer().has(accessKey);
    }

    private void enter(Player player) {
        if (world == null) {
            player.sendMessage(Component.text("The quarry is closed.", NamedTextColor.YELLOW));
            return;
        }
        if (player.getWorld().equals(world)) {
            player.sendMessage(Component.text("You are in the quarry. /quarry leave takes you back.", NamedTextColor.YELLOW));
            return;
        }
        if (!hasAccess(player)) {
            player.sendMessage(Component.text("The quarry opens to you once you craft a Condensed Iron Pickaxe:"
                    + " 3 Condensed Iron (9 × 64 iron ingots each) and 2 sticks.", NamedTextColor.YELLOW));
            return;
        }
        Location from = player.getLocation();
        player.getPersistentDataContainer().set(returnKey, PersistentDataType.STRING, encode(from));
        Location arrival = new Location(world, 0.5, world.getHighestBlockYAt(0, 0) + 1, 0.5, from.getYaw(), from.getPitch());
        player.teleportAsync(arrival).thenAccept(done -> {
            if (Boolean.TRUE.equals(done)) {
                player.sendMessage(Component.text("Welcome to the quarry. Mine stone with a condensed pickaxe for a chance"
                        + " at gems. /quarry leave takes you back.", NamedTextColor.GREEN));
            }
        });
    }

    private void leave(Player player) {
        if (world == null || !player.getWorld().equals(world)) {
            player.sendMessage(Component.text("You are not in the quarry.", NamedTextColor.YELLOW));
            return;
        }
        String saved = player.getPersistentDataContainer().get(returnKey, PersistentDataType.STRING);
        Location back = decode(saved).orElseGet(() -> plugin.getServer().getWorlds().getFirst().getSpawnLocation());
        player.teleportAsync(back).thenAccept(done -> {
            if (Boolean.TRUE.equals(done)) {
                player.sendMessage(Component.text("You left the quarry.", NamedTextColor.GREEN));
            }
        });
    }

    // ---- unlocking ----------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || hasAccess(player)) {
            return;
        }
        ItemStack result = event.getRecipe().getResult();
        ItemStack shown = event.getInventory().getResult();
        if (isUnlockingPickaxe(shown) || isUnlockingPickaxe(result)) {
            player.getPersistentDataContainer().set(accessKey, PersistentDataType.BYTE, (byte) 1);
            player.sendMessage(Component.text("You can now enter the quarry! Type /quarry to go there.", NamedTextColor.GOLD));
        }
    }

    private boolean isUnlockingPickaxe(ItemStack item) {
        return item != null && !item.isEmpty() && items.identifier().identify(item) instanceof CustomItemIdentification.Valid valid
                && valid.definition().id().equals(UNLOCKING_PICKAXE);
    }

    // ---- mining -------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH)
    void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (!block.getWorld().equals(world)) {
            return;
        }
        Player player = event.getPlayer();
        if (block.getType() != Material.STONE) {
            event.setCancelled(true);
            return;
        }
        if (!CondensedTools.isCondensedTool(items.identifier().identify(player.getInventory().getItemInMainHand()))) {
            event.setCancelled(true);
            player.sendActionBar(Component.text("Only a condensed pickaxe can mine the quarry.", NamedTextColor.RED));
            return;
        }
        event.setCancelled(false);
        event.setDropItems(false);
        event.setExpToDrop(0);
        regrowing.put(key(block.getX(), block.getY(), block.getZ()), new Pending(block.getX(), block.getY(), block.getZ(),
                System.currentTimeMillis() + settings.regrow().toMillis()));
        settings.roll(ThreadLocalRandom.current().nextDouble()).ifPresent(gem -> {
            ItemStack drop = items.factory().create(gem.definition());
            drop.editMeta(meta -> meta.setItemModel(NamespacedKey.minecraft(gem.look())));
            block.getWorld().dropItemNaturally(block.getLocation().add(0.5, 0.5, 0.5), drop);
            player.sendActionBar(Component.text("You found a " + gem.title() + "!", NamedTextColor.GOLD));
        });
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onPlace(BlockPlaceEvent event) {
        if (event.getBlock().getWorld().equals(world)) {
            event.setCancelled(true);
            event.getPlayer().sendActionBar(Component.text("Nothing can be built in the quarry.", NamedTextColor.RED));
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onBucket(PlayerBucketEmptyEvent event) {
        if (event.getBlock().getWorld().equals(world)) {
            event.setCancelled(true);
        }
    }

    // Gems are echo shards underneath; they must never be used up in a recipe.
    @EventHandler(priority = EventPriority.HIGH)
    void onPrepareCraft(PrepareItemCraftEvent event) {
        for (ItemStack item : event.getInventory().getMatrix()) {
            if (item != null && !item.isEmpty() && QuarryGems.of(items.identifier().identify(item)).isPresent()) {
                event.getInventory().setResult(null);
                return;
            }
        }
    }

    // Every second: put back the stone whose time is up, unless someone stands in that block.
    private void regrowDue() {
        if (world == null || regrowing.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<Long, Pending>> entries = regrowing.entrySet().iterator();
        while (entries.hasNext()) {
            Pending pending = entries.next().getValue();
            if (pending.dueAt > now || !world.isChunkLoaded(pending.x >> 4, pending.z >> 4)) {
                continue;
            }
            BoundingBox space = new BoundingBox(pending.x, pending.y, pending.z, pending.x + 1, pending.y + 1, pending.z + 1);
            if (!world.getNearbyEntities(space, entity -> entity instanceof Player).isEmpty()) {
                continue;
            }
            Block block = world.getBlockAt(pending.x, pending.y, pending.z);
            if (block.getType().isAir()) {
                block.setType(Material.STONE, false);
            }
            entries.remove();
        }
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (y & 0xFFF);
    }

    static String encode(Location location) {
        return location.getWorld().getUID() + ";" + location.getX() + ";" + location.getY() + ";" + location.getZ() + ";"
                + location.getYaw() + ";" + location.getPitch();
    }

    private Optional<Location> decode(String text) {
        if (text == null) {
            return Optional.empty();
        }
        try {
            String[] parts = text.split(";");
            World target = plugin.getServer().getWorld(UUID.fromString(parts[0]));
            if (target == null || target.equals(world)) {
                return Optional.empty();
            }
            return Optional.of(new Location(target, Double.parseDouble(parts[1]), Double.parseDouble(parts[2]),
                    Double.parseDouble(parts[3]), Float.parseFloat(parts[4]), Float.parseFloat(parts[5])));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}
