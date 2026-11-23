package com.ourserver.gamecore.travel;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * {@code /sethome} saves one home per player where they stand, inside the world border;
 * {@code /home} goes back to it. {@code /home} has a cooldown and cannot be used right after a
 * fight with another player (GDD 2.2 PvP). The home is kept in the player's own data.
 */
public final class HomeCommand {

    public static final String PERMISSION = "gamecore.home";

    private final Plugin plugin;
    private final HomeSettings settings;
    private final HomeRules rules;
    private final NamespacedKey homeKey;

    public HomeCommand(Plugin plugin, HomeSettings settings, CombatTags combat) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.rules = new HomeRules(settings, Objects.requireNonNull(combat, "combat"));
        this.homeKey = new NamespacedKey(plugin, "home");
    }

    public void register(Commands registrar) {
        registrar.register(build("sethome", this::setHome), "Saves your home where you stand");
        registrar.register(build("home", this::home), "Teleports you to your home");
    }

    LiteralCommandNode<CommandSourceStack> build(String name, Function<Player, Integer> action) {
        return Commands.literal(name)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> {
                    if (!(context.getSource().getSender() instanceof Player player)) {
                        context.getSource().getSender().sendMessage(
                                Component.text("Only players can use /" + name + ".", NamedTextColor.RED));
                        return 0;
                    }
                    return action.apply(player);
                })
                .build();
    }

    private int setHome(Player player) {
        Location here = player.getLocation();
        if (!here.getWorld().getWorldBorder().isInside(here)) {
            player.sendMessage(Component.text("You cannot set a home outside the world border.", NamedTextColor.RED));
            return 0;
        }
        HomeSpot spot = new HomeSpot(here.getWorld().getUID(), here.getX(), here.getY(), here.getZ(),
                here.getYaw(), here.getPitch());
        boolean replaced = player.getPersistentDataContainer().has(homeKey);
        player.getPersistentDataContainer().set(homeKey, PersistentDataType.STRING, spot.encode());
        player.sendMessage(Component.text((replaced ? "Home moved to " : "Home set at ") + here.getBlockX() + ", "
                + here.getBlockY() + ", " + here.getBlockZ() + ". Use /home to come back.", NamedTextColor.GREEN));
        return Command.SINGLE_SUCCESS;
    }

    private int home(Player player) {
        UUID id = player.getUniqueId();
        Optional<HomeSpot> saved = HomeSpot.decode(
                player.getPersistentDataContainer().get(homeKey, PersistentDataType.STRING));
        if (saved.isEmpty()) {
            player.sendMessage(Component.text("You have no home yet. Stand where you want it and type /sethome.",
                    NamedTextColor.YELLOW));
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
            player.sendMessage(Component.text("The world of your home is not loaded. Set a new home with /sethome.",
                    NamedTextColor.RED));
            return 0;
        }
        Location target = new Location(world, spot.x(), spot.y(), spot.z(), spot.yaw(), spot.pitch());
        if (!world.getWorldBorder().isInside(target)) {
            player.sendMessage(Component.text("Your home is now outside the world border. Set a new home with /sethome.",
                    NamedTextColor.RED));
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
            online.sendMessage(Component.text("Welcome home. You can use /home again in "
                    + settings.cooldown().toSeconds() + " s.", NamedTextColor.GREEN));
        });
        return Command.SINGLE_SUCCESS;
    }
}
