package com.ourserver.gamecore.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.economy.Wallet;
import com.ourserver.gamecore.economy.WalletService;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.logging.Level;

/**
 * {@code /balance} ({@code /bal}): shows a player their own wallet balance. {@code /balance history [page]}
 * lists their own ledger entries, newest first ({@link BalanceHistory}).
 *
 * <p>Only reads: a player without a wallet is told so, and nothing is created or paid. The command
 * returns as soon as the lookup is queued. The reply is sent later, on the main thread, and only to
 * the login session that asked: a player who logged out in between gets nothing, even if they are
 * back by then.
 *
 * <p>Each player has at most one lookup queued, so repeating the command cannot fill the database
 * queue that logins and transactions share.
 */
public final class BalanceCommand implements Listener {

    public static final String PERMISSION = "gamecore.balance";
    public static final String NAME = "balance";
    public static final String ALIAS = "bal";
    public static final String DESCRIPTION = "Shows your wallet balance";

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final Component PLAYERS_ONLY = MINI_MESSAGE.deserialize("<red>Only players can use this command.");
    private static final Component NO_PERMISSION =
            MINI_MESSAGE.deserialize("<red>You don't have permission to use this command.");
    private static final Component STILL_CHECKING = MINI_MESSAGE.deserialize("<yellow>Still checking your balance.");
    private static final Component NO_WALLET = MINI_MESSAGE.deserialize("<yellow>You don't have a wallet yet.");
    private static final Component LOOKUP_FAILED =
            MINI_MESSAGE.deserialize("<red>Could not read your balance. Please try again in a moment.");
    private static final Component HISTORY_FAILED =
            MINI_MESSAGE.deserialize("<red>Could not read your wallet history. Please try again in a moment.");

    private final WalletService wallets;
    private final Plugin plugin;
    // The lookup each player is waiting for. Removed through the request itself, so a late finish
    // of an older lookup can never remove a newer one.
    private final Map<UUID, Request> inFlight = new ConcurrentHashMap<>();

    public BalanceCommand(WalletService wallets, Plugin plugin) {
        this.wallets = Objects.requireNonNull(wallets, "wallets");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    /** Adds the command and its alias. An alias never replaces another plugin's command, so that is logged. */
    public void register(Commands registrar) {
        Set<String> labels = registrar.register(build(), DESCRIPTION, List.of(ALIAS));
        if (!labels.contains(ALIAS)) {
            plugin.getLogger().warning("/" + ALIAS + " is already taken by another command. Use /" + NAME + " instead.");
        }
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> run(context, this::balanceLookup))
                .then(Commands.literal("history")
                        .executes(context -> run(context, id -> historyLookup(id, 1)))
                        .then(Commands.argument("page", IntegerArgumentType.integer(1, BalanceHistory.MAX_PAGE))
                                .executes(context -> run(context,
                                        id -> historyLookup(id, IntegerArgumentType.getInteger(context, "page"))))))
                .build();
    }

    private Lookup balanceLookup(UUID id) {
        return new Lookup(wallets.wallet(id).thenApply(wallet -> wallet.map(BalanceCommand::balance).orElse(NO_WALLET)),
                LOOKUP_FAILED, "/" + NAME + " could not read the wallet of " + id);
    }

    private Lookup historyLookup(UUID id, int page) {
        return new Lookup(wallets.history(id, Long.MAX_VALUE, BalanceHistory.rowsToRead(page))
                .thenApply(entries -> BalanceHistory.page(entries, id, page, System.currentTimeMillis())),
                HISTORY_FAILED, "/" + NAME + " history could not read the ledger of " + id);
    }

    private int run(CommandContext<CommandSourceStack> context, Function<UUID, Lookup> lookup) {
        // The sender, never the executor: /execute as <other> changes only the executor, and the
        // balance shown must belong to whoever typed the command.
        CommandSender sender = context.getSource().getSender();
        if (!(sender instanceof Player player)) {
            sender.sendMessage(PLAYERS_ONLY);
            return 0;
        }
        if (!player.hasPermission(PERMISSION)) {
            sender.sendMessage(NO_PERMISSION);
            return 0;
        }
        UUID id = player.getUniqueId();
        Request request = new Request(player);
        // A lookup left over from an earlier login session does not count: this session never asked for it.
        Request current = inFlight.compute(id,
                (ignored, running) -> running != null && running.isFrom(player) ? running : request);
        if (current != request) {
            sender.sendMessage(STILL_CHECKING);
            return 0;
        }
        Lookup started;
        try {
            started = lookup.apply(id);
        } catch (RuntimeException e) {
            started = new Lookup(CompletableFuture.failedFuture(e), LOOKUP_FAILED,
                    "/" + NAME + " could not start a lookup for " + id);
        }
        Lookup running = started;
        running.reply().whenComplete((reply, failure) -> deliver(id, request, running, reply, failure));
        return Command.SINGLE_SUCCESS;
    }

    /** Forgets what this login session was waiting for, unless it has already been replaced by a newer session's. */
    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        inFlight.computeIfPresent(player.getUniqueId(),
                (ignored, running) -> running.isFrom(player) ? null : running);
    }

    // Usually on the database thread, so the Paper API is not touched here except to get to the main thread.
    private void deliver(UUID id, Request request, Lookup lookup, Component reply, Throwable failure) {
        if (failure != null) {
            plugin.getLogger().log(Level.WARNING, lookup.failureLog(), failure);
        }
        Component message = failure != null ? lookup.failed() : reply;
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> reply(id, request, message));
        } catch (RuntimeException e) {
            // The scheduler refuses a plugin that is being disabled. Nothing would report this otherwise.
            inFlight.remove(id, request);
            plugin.getLogger().log(Level.WARNING, "/" + NAME + " dropped the reply to " + id
                    + ": the scheduler refused it", e);
        }
    }

    private void reply(UUID id, Request request, Component message) {
        // Gone or replaced: that session logged out, so this result is no longer wanted.
        if (!inFlight.remove(id, request) || !plugin.isEnabled()) {
            return;
        }
        Player player = plugin.getServer().getPlayer(id);
        if (player == null || !request.isFrom(player)) {
            return;
        }
        player.sendMessage(message);
    }

    private static Component balance(Wallet wallet) {
        return MINI_MESSAGE.deserialize("<green>Your balance: <amount> coins",
                Placeholder.unparsed("amount", wallet.balance().format()));
    }

    // A started read, what to tell the player if it fails, and what to log then.
    private record Lookup(CompletableFuture<Component> reply, Component failed, String failureLog) {
    }

    // One lookup, compared by identity. The server makes a new Player object for each login, and the
    // reference is weak so a lookup that never finishes cannot keep a player who left in memory.
    private static final class Request {

        private final WeakReference<Player> session;

        Request(Player player) {
            this.session = new WeakReference<>(player);
        }

        boolean isFrom(Player player) {
            return session.get() == player;
        }
    }
}
