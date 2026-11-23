package com.ourserver.gamecore.rtp;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.claims.ClaimIndex;
import com.ourserver.gamecore.travel.CombatTags;
import com.ourserver.gamecore.travel.WorldBorders;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;

/**
 * {@code /rtp}: a random safe spot on the surface of the overworld, between two distances from
 * the world spawn, inside the world border and away from active claims. A cooldown limits how
 * often it is used, and a player hit by another player shortly before cannot use it to escape a
 * fight (GDD 2.2 PvP).
 *
 * <p>Target chunks are loaded asynchronously and checked on the main thread; the cooldown is spent
 * only when the teleport happens.
 */
public final class RtpCommand {

    public static final String NAME = "rtp";
    public static final String PERMISSION = "gamecore.rtp";
    public static final String DESCRIPTION = "Teleports you to a random safe place in the wild";

    private final Plugin plugin;
    private final ClaimIndex claims;
    private final RtpSettings settings;
    private final RtpRules rules;
    private final Set<UUID> searching = ConcurrentHashMap.newKeySet();

    public RtpCommand(Plugin plugin, ClaimIndex claims, RtpSettings settings, CombatTags combat) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.rules = new RtpRules(settings, Objects.requireNonNull(combat, "combat"));
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> {
                    if (!(context.getSource().getSender() instanceof Player player)) {
                        context.getSource().getSender().sendMessage(Component.text("Only players can use /rtp.", NamedTextColor.RED));
                        return 0;
                    }
                    return start(player);
                })
                .build();
    }

    private int start(Player player) {
        World world = player.getWorld();
        if (world.getEnvironment() != World.Environment.NORMAL) {
            player.sendMessage(Component.text("/rtp works only in the overworld.", NamedTextColor.RED));
            return 0;
        }
        UUID id = player.getUniqueId();
        Optional<String> blocked = rules.blocked(id, System.currentTimeMillis());
        if (blocked.isPresent()) {
            player.sendMessage(Component.text(blocked.get(), NamedTextColor.YELLOW));
            return 0;
        }
        int max = RtpRules.effectiveMax(settings, world.getWorldBorder().getSize());
        if (max <= settings.minRadius()) {
            player.sendMessage(Component.text("The world border is too small for /rtp.", NamedTextColor.RED));
            return 0;
        }
        if (!searching.add(id)) {
            player.sendMessage(Component.text("Still looking for a place.", NamedTextColor.YELLOW));
            return 0;
        }
        player.sendMessage(Component.text("Looking for a safe place...", NamedTextColor.GRAY));
        attempt(id, world, max, 1);
        return Command.SINGLE_SUCCESS;
    }

    private void attempt(UUID id, World world, int max, int attempt) {
        Location spawn = world.getSpawnLocation();
        int[] target = RtpRules.pick(settings.minRadius(), max, spawn.getBlockX(), spawn.getBlockZ(),
                ThreadLocalRandom.current());
        world.getChunkAtAsync(target[0] >> 4, target[1] >> 4).whenComplete((chunk, failure) -> {
            // Paper completes chunk futures on the main thread.
            Player player = plugin.getServer().getPlayer(id);
            if (player == null || !plugin.isEnabled()) {
                searching.remove(id);
                return;
            }
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING, "/rtp could not load a chunk", failure);
            }
            Optional<Location> spot = failure == null ? check(world, target[0], target[1]) : Optional.empty();
            if (spot.isPresent()) {
                teleport(player, spot.get());
            } else if (attempt < RtpRules.ATTEMPTS) {
                attempt(id, world, max, attempt + 1);
            } else {
                searching.remove(id);
                player.sendMessage(Component.text("Could not find a safe place. Try again.", NamedTextColor.RED));
            }
        });
    }

    // Main thread, with the chunk loaded.
    private Optional<Location> check(World world, int x, int z) {
        int m = RtpRules.CLAIM_MARGIN;
        if (!WorldBorders.inside(world, x - m, z - m, x + m, z + m)) {
            return Optional.empty();
        }
        long now = System.currentTimeMillis();
        for (int[] offset : new int[][]{{0, 0}, {m, m}, {m, -m}, {-m, m}, {-m, -m}}) {
            if (claims.at(world.getUID(), x + offset[0], z + offset[1], now).isPresent()) {
                return Optional.empty();
            }
        }
        Block ground = world.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
        Block feet = ground.getRelative(0, 1, 0);
        Block head = ground.getRelative(0, 2, 0);
        if (!RtpRules.safe(ground.getType().name(), ground.getType().isSolid(), feet.isPassable() && !feet.isLiquid(),
                head.isPassable() && !head.isLiquid())) {
            return Optional.empty();
        }
        return Optional.of(new Location(world, x + 0.5, ground.getY() + 1, z + 0.5));
    }

    private void teleport(Player player, Location spot) {
        UUID id = player.getUniqueId();
        player.teleportAsync(spot).whenComplete((done, failure) -> {
            searching.remove(id);
            Player online = plugin.getServer().getPlayer(id);
            if (online == null) {
                return;
            }
            if (failure != null || !Boolean.TRUE.equals(done)) {
                online.sendMessage(Component.text("The teleport did not happen. Try again.", NamedTextColor.RED));
                return;
            }
            rules.used(id, System.currentTimeMillis());
            online.sendMessage(Component.text("Teleported to " + spot.getBlockX() + ", " + spot.getBlockY() + ", "
                    + spot.getBlockZ() + ". You can use /rtp again in " + RtpRules.format(settings.cooldown().toSeconds())
                    + ".", NamedTextColor.GREEN));
        });
    }
}
