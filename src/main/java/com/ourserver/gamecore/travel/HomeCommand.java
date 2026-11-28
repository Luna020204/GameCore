package com.ourserver.gamecore.travel;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import com.ourserver.gamecore.claims.ClaimArea;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.logging.Level;

/**
 * {@code /sethome [n]} saves numbered home {@code n} (1 when left out) where the player stands,
 * inside the world border; {@code /home [n]} goes back to it, and {@code /homes} lists them. Each
 * player has {@code home.max-homes} slots. {@code /home} has a cooldown and cannot be used right
 * after a fight with another player (GDD 2.2 PvP). Homes are kept in the player's own data.
 */
public final class HomeCommand {

    public static final String PERMISSION = "gamecore.home";

    private final Plugin plugin;
    private final HomeSettings settings;
    private final HomeRules rules;

    public HomeCommand(Plugin plugin, HomeSettings settings, CombatTags combat) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.rules = new HomeRules(settings, Objects.requireNonNull(combat, "combat"));
    }

    public void register(Commands registrar) {
        registrar.register(build("sethome", this::setHome), "Saves a numbered home where you stand");
        registrar.register(build("home", this::home), "Teleports you to one of your homes");
        registrar.register(Commands.literal("homes")
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> {
                    if (context.getSource().getSender() instanceof Player player) {
                        player.sendMessage(list(player));
                        return Command.SINGLE_SUCCESS;
                    }
                    context.getSource().getSender().sendMessage(Component.text("Only players can use /homes.", NamedTextColor.RED));
                    return 0;
                })
                .build(), "Lists your homes");
    }

    LiteralCommandNode<CommandSourceStack> build(String name, BiFunction<Player, Integer, Integer> action) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal(name)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> run(context.getSource(), name, 1, action));
        return root.then(Commands.argument("number", IntegerArgumentType.integer(1, settings.maxHomes()))
                        .executes(context -> run(context.getSource(), name,
                                IntegerArgumentType.getInteger(context, "number"), action)))
                .build();
    }

    private static int run(CommandSourceStack source, String name, int slot, BiFunction<Player, Integer, Integer> action) {
        if (!(source.getSender() instanceof Player player)) {
            source.getSender().sendMessage(Component.text("Only players can use /" + name + ".", NamedTextColor.RED));
            return 0;
        }
        return action.apply(player, slot);
    }

    /** The data key of home {@code slot}; home 1 keeps the key used before homes were numbered. */
    static String keyName(int slot) {
        return slot == 1 ? "home" : "home_" + slot;
    }

    private NamespacedKey key(int slot) {
        return new NamespacedKey(plugin, keyName(slot));
    }

    private Optional<HomeSpot> saved(PersistentDataContainer data, int slot) {
        return HomeSpot.decode(data.get(key(slot), PersistentDataType.STRING));
    }

    private int setHome(Player player, int slot) {
        Location here = player.getLocation();
        if (!here.getWorld().getWorldBorder().isInside(here)) {
            player.sendMessage(Component.text("You cannot set a home outside the world border.", NamedTextColor.RED));
            return 0;
        }
        if (here.getWorld().getName().equals("quarry")) {
            player.sendMessage(Component.text("You cannot set a home in the quarry. /quarry takes you there.", NamedTextColor.RED));
            return 0;
        }
        HomeSpot spot = new HomeSpot(here.getWorld().getUID(), here.getX(), here.getY(), here.getZ(),
                here.getYaw(), here.getPitch());
        PersistentDataContainer data = player.getPersistentDataContainer();
        boolean replaced = data.has(key(slot));
        data.set(key(slot), PersistentDataType.STRING, spot.encode());
        player.sendMessage(Component.text("Home " + slot + (replaced ? " moved to " : " set at ") + here.getBlockX()
                + ", " + here.getBlockY() + ", " + here.getBlockZ() + ". Use /home " + slot + " to come back.",
                NamedTextColor.GREEN));
        return Command.SINGLE_SUCCESS;
    }

    private Component list(Player player) {
        PersistentDataContainer data = player.getPersistentDataContainer();
        List<String> lines = new ArrayList<>();
        for (int slot = 1; slot <= settings.maxHomes(); slot++) {
            Optional<HomeSpot> spot = saved(data, slot);
            if (spot.isPresent()) {
                World world = plugin.getServer().getWorld(spot.get().world());
                lines.add(slot + ": " + (world == null ? "?" : world.getName()) + " " + (int) Math.floor(spot.get().x())
                        + ", " + (int) Math.floor(spot.get().y()) + ", " + (int) Math.floor(spot.get().z()));
            } else {
                lines.add(slot + ": (empty)");
            }
        }
        return Component.text("Your homes (/home <number>, /sethome <number>):", NamedTextColor.GOLD)
                .appendNewline().append(Component.text(String.join("\n", lines), NamedTextColor.GRAY));
    }

    private int home(Player player, int slot) {
        UUID id = player.getUniqueId();
        Optional<HomeSpot> saved = saved(player.getPersistentDataContainer(), slot);
        if (saved.isEmpty()) {
            player.sendMessage(Component.text("Home " + slot + " is not set. Stand where you want it and type /sethome "
                    + slot + ". /homes lists your homes.", NamedTextColor.YELLOW));
            return 0;
        }
        Optional<String> blocked = rules.blocked(id, System.currentTimeMillis());
        if (blocked.isPresent()) {
            player.sendMessage(Component.text(blocked.get(), NamedTextColor.YELLOW));
            return 0;
        }
        HomeSpot spot = saved.get();
        World world = plugin.getServer().getWorld(spot.world());
        if (world == null) {
            player.sendMessage(Component.text("The world of home " + slot + " is not loaded. Set it again with /sethome "
                    + slot + ".", NamedTextColor.RED));
            return 0;
        }
        Location target = new Location(world, spot.x(), spot.y(), spot.z(), spot.yaw(), spot.pitch());
        if (!world.getWorldBorder().isInside(target)) {
            player.sendMessage(Component.text("Home " + slot + " is now outside the world border. Set it again with"
                    + " /sethome " + slot + ".", NamedTextColor.RED));
            return 0;
        }
        player.teleportAsync(target).whenComplete((done, failure) -> {
            Player online = plugin.getServer().getPlayer(id);
            if (online == null) {
                return;
            }
            if (failure != null || !Boolean.TRUE.equals(done)) {
                online.sendMessage(Component.text("The teleport did not happen. Try again.", NamedTextColor.RED));
                return;
            }
            rules.used(id, System.currentTimeMillis());
            online.sendMessage(Component.text("Welcome to home " + slot + ". You can use /home again in "
                    + settings.cooldown().toSeconds() + " s.", NamedTextColor.GREEN));
        });
        return Command.SINGLE_SUCCESS;
    }

    /**
     * {@code /claim tp}: takes the player to a safe spot near the middle of {@code area}. It shares
     * the cooldown and the fight block with {@code /home}, and spends the cooldown only on success.
     */
    public void toClaim(Player player, ClaimArea area, String name, Runnable onArrival) {
        UUID id = player.getUniqueId();
        Optional<String> blocked = rules.blocked(id, System.currentTimeMillis(), "/claim tp");
        if (blocked.isPresent()) {
            player.sendMessage(Component.text(blocked.get(), NamedTextColor.YELLOW));
            return;
        }
        World world = plugin.getServer().getWorld(area.world());
        if (world == null) {
            player.sendMessage(Component.text("The world of " + name + " is not loaded.", NamedTextColor.RED));
            return;
        }
        List<int[]> columns = TeleportSpots.candidates(area.minX(), area.minZ(), area.maxX(), area.maxZ());
        int[] centre = columns.getFirst();
        world.getChunkAtAsync(centre[0] >> 4, centre[1] >> 4).whenComplete((chunk, failure) -> {
            // Paper completes chunk futures on the main thread.
            Player online = plugin.getServer().getPlayer(id);
            if (online == null || !plugin.isEnabled()) {
                return;
            }
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING, "/claim tp could not load a chunk", failure);
            }
            Optional<Location> spot = failure == null ? safeSpot(world, columns) : Optional.empty();
            if (spot.isEmpty()) {
                online.sendMessage(Component.text("Could not find a safe spot in the middle of " + name
                        + ". Stand in it, set a home with /sethome and use /home instead.", NamedTextColor.RED));
                return;
            }
            Location target = spot.get();
            target.setYaw(online.getLocation().getYaw());
            target.setPitch(online.getLocation().getPitch());
            Runnable landed = Objects.requireNonNull(onArrival, "onArrival");
            online.teleportAsync(target).whenComplete((done, error) -> {
                Player arrived = plugin.getServer().getPlayer(id);
                if (arrived == null) {
                    return;
                }
                if (error != null || !Boolean.TRUE.equals(done)) {
                    arrived.sendMessage(Component.text("The teleport did not happen. Try again.", NamedTextColor.RED));
                    return;
                }
                rules.used(id, System.currentTimeMillis());
                arrived.sendMessage(Component.text("Welcome to your " + name + ". Its edge shows for 10 seconds"
                        + " (/claim show shows it again). You can teleport again in " + settings.cooldown().toSeconds()
                        + " s.", NamedTextColor.GREEN));
                landed.run();
            });
        });
    }

    // Main thread. The first safe column whose chunk is loaded (the centre's chunk always is); with no dry
    // ground, the first column with open water on top.
    private static Optional<Location> safeSpot(World world, List<int[]> columns) {
        Optional<Location> dry = dryGround(world, columns);
        if (dry.isPresent() || world.getEnvironment() == World.Environment.NETHER) {
            return dry;
        }
        for (int[] column : columns) {
            if (!world.isChunkLoaded(column[0] >> 4, column[1] >> 4)) {
                continue;
            }
            Block top = world.getHighestBlockAt(column[0], column[1], HeightMap.WORLD_SURFACE);
            Block feet = top.getRelative(0, 1, 0);
            Block head = top.getRelative(0, 2, 0);
            if (TeleportSpots.safeOnWater(top.getType().name(), feet.getType().name(), feet.isPassable() && !feet.isLiquid(),
                    head.getType().name(), head.isPassable() && !head.isLiquid())) {
                return Optional.of(new Location(world, column[0] + 0.5, top.getY() + 1, column[1] + 0.5));
            }
        }
        return Optional.empty();
    }

    private static Optional<Location> dryGround(World world, List<int[]> columns) {
        for (int[] column : columns) {
            int x = column[0];
            int z = column[1];
            if (!world.isChunkLoaded(x >> 4, z >> 4)) {
                continue;
            }
            Optional<Integer> y = world.getEnvironment() == World.Environment.NETHER
                    ? netherFloor(world, x, z) : surface(world, x, z);
            if (y.isPresent()) {
                return Optional.of(new Location(world, x + 0.5, y.get() + 1, z + 0.5));
            }
        }
        return Optional.empty();
    }

    private static Optional<Integer> surface(World world, int x, int z) {
        Block ground = world.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
        return standable(ground) ? Optional.of(ground.getY()) : Optional.empty();
    }

    // The Nether has a bedrock roof, so search down from under it for the first floor with room above.
    private static Optional<Integer> netherFloor(World world, int x, int z) {
        int top = Math.min(world.getLogicalHeight(), world.getMaxHeight()) - 3;
        for (int y = top; y > world.getMinHeight(); y--) {
            Block ground = world.getBlockAt(x, y, z);
            if (standable(ground)) {
                return Optional.of(y);
            }
        }
        return Optional.empty();
    }

    private static boolean standable(Block ground) {
        Block feet = ground.getRelative(0, 1, 0);
        Block head = ground.getRelative(0, 2, 0);
        return TeleportSpots.safe(ground.getType().name(), ground.getType().isSolid(),
                feet.getType().name(), feet.isPassable() && !feet.isLiquid(),
                head.getType().name(), head.isPassable() && !head.isLiquid());
    }
}
