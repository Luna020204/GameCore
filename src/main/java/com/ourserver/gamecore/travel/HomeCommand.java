package com.ourserver.gamecore.travel;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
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
}
