package com.ourserver.gamecore.terminal;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.claims.ActiveClaim;
import com.ourserver.gamecore.claims.ClaimAction;
import com.ourserver.gamecore.claims.ClaimIndex;
import com.ourserver.gamecore.claims.ClaimRole;
import com.ourserver.gamecore.economy.Money;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.OfflinePlayer;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * {@code /terminal} (GDD 4.5 minimal UI; the GDD's proposed commands, not yet approved). Works on the
 * Auto-Sell Terminal the player is looking at, within {@value #REACH} blocks.
 *
 * <ul>
 *   <li>{@code /terminal info}: owner, recipient, whether it is selling and why not, last sale.
 *       Anyone may look.</li>
 *   <li>{@code /terminal recipient <player>}, {@code /terminal owner <player>},
 *       {@code /terminal pause}, {@code /terminal resume}:
 *       use active Claim roles where applicable (GDD 4.4).</li>
 * </ul>
 */
final class TerminalCommand {

    static final String PERMISSION = "gamecore.terminal";
    static final String ADMIN_PERMISSION = "gamecore.admin";
    static final String NAME = "terminal";
    static final String DESCRIPTION = "Shows and changes the Auto-Sell Terminal you are looking at";
    static final int REACH = 5;

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final Component PLAYERS_ONLY = MINI_MESSAGE.deserialize("<red>Only players can use this command.");
    private static final Component NOT_LOOKING =
            MINI_MESSAGE.deserialize("<yellow>Look at an Auto-Sell Terminal within " + REACH + " blocks.");
    private static final Component DAMAGED =
            MINI_MESSAGE.deserialize("<red>This terminal's data is damaged, so it does not sell. Break it to get it back.");
    private static final Component ACCESS_DENIED =
            MINI_MESSAGE.deserialize("<red>You do not have permission to make that terminal change.");
    private static final Component UNKNOWN_PLAYER =
            MINI_MESSAGE.deserialize("<red>No player with that name has played on this server.");
    private static final Component SAVE_FAILED = MINI_MESSAGE.deserialize("<red>Could not save the change. Try again.");

    private final Plugin plugin;
    private final TerminalBlocks blocks;
    private final ClaimIndex claims;

    TerminalCommand(Plugin plugin, TerminalBlocks blocks, ClaimIndex claims) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
        this.claims = Objects.requireNonNull(claims, "claims");
    }

    void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> withTerminal(context, this::info))
                .then(Commands.literal("info").executes(context -> withTerminal(context, this::info)))
                .then(Commands.literal("pause").executes(context -> withTerminal(context, (p, b, d) -> setPaused(p, b, d, true))))
                .then(Commands.literal("resume").executes(context -> withTerminal(context, (p, b, d) -> setPaused(p, b, d, false))))
                .then(Commands.literal("recipient")
                        .then(Commands.argument("player", StringArgumentType.word())
                                .executes(context -> withTerminal(context, (p, b, d) ->
                                        setPlayer(p, b, d, StringArgumentType.getString(context, "player"), Change.RECIPIENT)))))
                .then(Commands.literal("owner")
                        .then(Commands.argument("player", StringArgumentType.word())
                                .executes(context -> withTerminal(context, (p, b, d) ->
                                        setPlayer(p, b, d, StringArgumentType.getString(context, "player"), Change.OWNER)))))
                .build();
    }

    private interface Action {
        int run(Player player, Block block, TerminalBlockData data);
    }

    private int withTerminal(CommandContext<CommandSourceStack> context, Action action) {
        CommandSender sender = context.getSource().getSender();
        if (!(sender instanceof Player player)) {
            sender.sendMessage(PLAYERS_ONLY);
            return 0;
        }
        Block block = player.getTargetBlockExact(REACH);
        TerminalBlockData.Decoded decoded = block == null ? new TerminalBlockData.Decoded.NotTerminal() : blocks.read(block);
        if (decoded instanceof TerminalBlockData.Decoded.Corrupt) {
            player.sendMessage(DAMAGED);
            return 0;
        }
        if (!(decoded instanceof TerminalBlockData.Decoded.Terminal terminal)) {
            player.sendMessage(NOT_LOOKING);
            return 0;
        }
        return action.run(player, block, terminal.data());
    }

    private int info(Player player, Block block, TerminalBlockData data) {
        TerminalStatus status = block.getState(false) instanceof Barrel barrel ? blocks.readStatus(barrel) : TerminalStatus.NEW;
        boolean ownerOnline = plugin.getServer().getPlayer(data.registeredOwner()) != null;
        long now = System.currentTimeMillis();
        boolean claimActive = block.getState(false) instanceof Barrel bound
                && blocks.readClaim(bound).map(binding -> binding.allowsSelling(
                        binding.claimId() == null ? java.util.Optional.empty() : claims.byId(binding.claimId()), now))
                .orElse(true);
        String state = state(status.paused(), ownerOnline, claimActive);
        player.sendMessage(MINI_MESSAGE.deserialize(
                "<gold>Auto-Sell Terminal</gold>\n"
                        + "<gray>Owner: <white><owner></white>\n"
                        + "<gray>Payout recipient: <white><recipient></white>\n"
                        + "<gray>Status: <state>\n"
                        + "<gray>Last sale: <white><last></white>",
                TagResolver.resolver(
                        Placeholder.unparsed("owner", name(data.registeredOwner())),
                        Placeholder.unparsed("recipient", name(data.payoutRecipient())),
                        Placeholder.parsed("state", state),
                        Placeholder.unparsed("last", lastSale(status, System.currentTimeMillis())))));
        return Command.SINGLE_SUCCESS;
    }

    private int setPaused(Player player, Block block, TerminalBlockData data, boolean paused) {
        if (!mayChange(player, block, data, Change.OPERATE)) {
            player.sendMessage(ACCESS_DENIED);
            return 0;
        }
        TerminalStatus status = block.getState(false) instanceof Barrel barrel ? blocks.readStatus(barrel) : TerminalStatus.NEW;
        if (!blocks.writeStatus(block, status.withPaused(paused))) {
            player.sendMessage(SAVE_FAILED);
            return 0;
        }
        player.sendMessage(MINI_MESSAGE.deserialize(paused
                ? "<yellow>Terminal paused. It keeps its stock and stops selling until you /terminal resume."
                : "<green>Terminal resumed. It sells every 60 seconds while you are online."));
        return Command.SINGLE_SUCCESS;
    }

    private int setPlayer(Player player, Block block, TerminalBlockData data, String name, Change change) {
        if (!mayChange(player, block, data, change)) {
            player.sendMessage(ACCESS_DENIED);
            return 0;
        }
        OfflinePlayer target = plugin.getServer().getOfflinePlayerIfCached(name);
        if (target == null || !(target.isOnline() || target.hasPlayedBefore())) {
            player.sendMessage(UNKNOWN_PLAYER);
            return 0;
        }
        // write() copies the whole block entity, so the paused flag and last sale stay as they are.
        TerminalBlockData updated = change == Change.OWNER
                ? data.withRegisteredOwner(target.getUniqueId())
                : data.withPayoutRecipient(target.getUniqueId());
        if (!blocks.write(block, updated)) {
            player.sendMessage(SAVE_FAILED);
            return 0;
        }
        String message = change == Change.OWNER
                ? "<green>This terminal now sells while <name> is online."
                : "<green>Sales from this terminal now pay <name>.";
        player.sendMessage(MINI_MESSAGE.deserialize(message,
                Placeholder.unparsed("name", target.getName() == null ? name : target.getName())));
        return Command.SINGLE_SUCCESS;
    }

    private boolean mayChange(Player player, Block block, TerminalBlockData data, Change change) {
        Optional<ActiveClaim> claim = claims.at(block.getWorld().getUID(), block.getX(), block.getZ(),
                System.currentTimeMillis());
        UUID actor = player.getUniqueId();
        boolean registeredOwnerOrAdmin = actor.equals(data.registeredOwner()) || player.hasPermission(ADMIN_PERMISSION);
        return mayChange(claim.map(active -> active.roleOf(actor)), registeredOwnerOrAdmin, change);
    }

    static boolean mayChange(Optional<ClaimRole> role, boolean registeredOwnerOrAdmin, Change change) {
        return role.map(value -> switch (change) {
                    case OPERATE -> value.allows(ClaimAction.BUILD);
                    case RECIPIENT, OWNER -> value == ClaimRole.OWNER;
                })
                .orElse(change != Change.OWNER && registeredOwnerOrAdmin);
    }

    enum Change {
        OPERATE, RECIPIENT, OWNER
    }

    private String name(UUID id) {
        String name = plugin.getServer().getOfflinePlayer(id).getName();
        return name == null ? id.toString() : name;
    }

    /** MiniMessage text for the selling state. */
    static String state(boolean paused, boolean ownerOnline, boolean claimActive) {
        if (!claimActive) {
            return "<red>Stopped (its claim expired)";
        }
        return state(paused, ownerOnline);
    }

    static String state(boolean paused, boolean ownerOnline) {
        if (paused) {
            return "<yellow>Paused";
        }
        return ownerOnline ? "<green>Selling every 60 seconds" : "<red>Stopped (owner offline)";
    }

    /** {@code 12.34 coins, 5 minutes ago}, or {@code none yet}. */
    static String lastSale(TerminalStatus status, long now) {
        OptionalLong minor = status.lastSaleMinor();
        OptionalLong at = status.lastSaleAt();
        if (minor.isEmpty() || at.isEmpty()) {
            return "none yet";
        }
        return Money.ofMinor(minor.getAsLong()).format() + " coins, " + ago(Math.max(0, now - at.getAsLong()));
    }

    static String ago(long millis) {
        Duration duration = Duration.ofMillis(millis);
        if (duration.toMinutes() < 1) {
            return "just now";
        }
        if (duration.toHours() < 1) {
            return plural(duration.toMinutes(), "minute") + " ago";
        }
        if (duration.toDays() < 1) {
            return plural(duration.toHours(), "hour") + " ago";
        }
        return plural(duration.toDays(), "day") + " ago";
    }

    private static String plural(long count, String unit) {
        return count + " " + unit + (count == 1 ? "" : "s");
    }
}
