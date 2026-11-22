package com.ourserver.gamecore.admin;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.claims.ActiveClaim;
import com.ourserver.gamecore.claims.Claim;
import com.ourserver.gamecore.claims.ClaimService;
import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.Migrations;
import com.ourserver.gamecore.economy.LedgerEntry;
import com.ourserver.gamecore.economy.MarketResource;
import com.ourserver.gamecore.economy.MarketSettings;
import com.ourserver.gamecore.economy.MarketSupply;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.PriceCurve;
import com.ourserver.gamecore.economy.Reason;
import com.ourserver.gamecore.economy.TransactionId;
import com.ourserver.gamecore.economy.WalletResult;
import com.ourserver.gamecore.economy.WalletService;
import com.ourserver.gamecore.terminal.TerminalInspector;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.logging.Level;

/**
 * {@code /gcadmin} (GDD 6.2 admin tools), permission {@value #PERMISSION}:
 *
 * <ul>
 *   <li>{@code status}: schema version, database state, TPS, players, the auto-sell stop</li>
 *   <li>{@code autosell stop|resume|status}: the emergency stop for Auto-Sell Terminals</li>
 *   <li>{@code wallet grant|take <player> <amount>}, {@code wallet reset <player>}: tester wallets</li>
 *   <li>{@code tx <transactionId>}: one ledger entry</li>
 *   <li>{@code market}: V, price-curve inputs and the current price per resource</li>
 *   <li>{@code terminal}: owner, recipient, state, claim and stock of the terminal looked at</li>
 *   <li>{@code claim expire-in <seconds>}: test tool, moves the expiry of the claim stood in</li>
 *   <li>{@code log [count]}: recent admin events</li>
 * </ul>
 *
 * Every change is written to the admin event log, apart from player economy activity. Wallet
 * changes use reasons {@code admin.grant}, {@code admin.take} and {@code admin.reset} and
 * transaction IDs {@code admin:<uuid>}, so they can be told from real trading in the ledger too.
 */
public final class AdminCommand {

    public static final String PERMISSION = "gamecore.admin";
    public static final String NAME = "gcadmin";
    public static final String DESCRIPTION = "GameCore admin tools";

    static final Reason GRANT = Reason.of("admin.grant");
    static final Reason TAKE = Reason.of("admin.take");
    static final Reason RESET = Reason.of("admin.reset");

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final Plugin plugin;
    private final DatabaseManager database;
    private final WalletService wallets;
    private final AdminAudit audit;
    private final AutoSellSwitch autoSell;
    private final MarketSettings marketSettings;
    private final MarketSupply marketSupply;
    private final ClaimService claims;
    private final TerminalInspector terminals;

    public AdminCommand(Plugin plugin, DatabaseManager database, WalletService wallets, AdminAudit audit,
                        AutoSellSwitch autoSell, MarketSettings marketSettings, MarketSupply marketSupply,
                        ClaimService claims, TerminalInspector terminals) {
        this.marketSettings = Objects.requireNonNull(marketSettings, "marketSettings");
        this.marketSupply = Objects.requireNonNull(marketSupply, "marketSupply");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.terminals = Objects.requireNonNull(terminals, "terminals");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.database = Objects.requireNonNull(database, "database");
        this.wallets = Objects.requireNonNull(wallets, "wallets");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.autoSell = Objects.requireNonNull(autoSell, "autoSell");
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> usage(context.getSource().getSender()))
                .then(Commands.literal("status").executes(context -> status(context.getSource().getSender())))
                .then(Commands.literal("autosell")
                        .executes(context -> autoSellStatus(context.getSource().getSender()))
                        .then(Commands.literal("status").executes(context -> autoSellStatus(context.getSource().getSender())))
                        .then(Commands.literal("stop").executes(context -> setAutoSell(context.getSource().getSender(), true)))
                        .then(Commands.literal("resume").executes(context -> setAutoSell(context.getSource().getSender(), false))))
                .then(Commands.literal("wallet")
                        .then(Commands.literal("grant").then(Commands.argument("player", StringArgumentType.word())
                                .then(Commands.argument("amount", StringArgumentType.word())
                                        .executes(context -> grantOrTake(context.getSource().getSender(),
                                                StringArgumentType.getString(context, "player"),
                                                StringArgumentType.getString(context, "amount"), true)))))
                        .then(Commands.literal("take").then(Commands.argument("player", StringArgumentType.word())
                                .then(Commands.argument("amount", StringArgumentType.word())
                                        .executes(context -> grantOrTake(context.getSource().getSender(),
                                                StringArgumentType.getString(context, "player"),
                                                StringArgumentType.getString(context, "amount"), false)))))
                        .then(Commands.literal("reset").then(Commands.argument("player", StringArgumentType.word())
                                .executes(context -> reset(context.getSource().getSender(),
                                        StringArgumentType.getString(context, "player"))))))
                .then(Commands.literal("tx").then(Commands.argument("id", StringArgumentType.greedyString())
                        .executes(context -> transaction(context.getSource().getSender(),
                                StringArgumentType.getString(context, "id")))))
                .then(Commands.literal("market").executes(context -> market(context.getSource().getSender())))
                .then(Commands.literal("terminal").executes(context -> terminal(context.getSource().getSender())))
                .then(Commands.literal("claim").then(Commands.literal("expire-in")
                        .then(Commands.argument("seconds", IntegerArgumentType.integer(1, 30 * 24 * 3600))
                                .executes(context -> claimExpireIn(context.getSource().getSender(),
                                        IntegerArgumentType.getInteger(context, "seconds"))))))
                .then(Commands.literal("log")
                        .executes(context -> log(context.getSource().getSender(), 10))
                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 50))
                                .executes(context -> log(context.getSource().getSender(),
                                        IntegerArgumentType.getInteger(context, "count")))))
                .build();
    }

    private int usage(CommandSender sender) {
        // No "|": the game font draws it like an "l".
        sender.sendMessage(MINI_MESSAGE.deserialize("<gold>/gcadmin</gold> <gray>status, autosell stop/resume/status,"
                + " wallet grant/take <player> <amount>, wallet reset <player>, tx <id>, market, terminal,"
                + " claim expire-in <seconds>, log [count]"));
        return Command.SINGLE_SUCCESS;
    }

    private int status(CommandSender sender) {
        double[] tps = plugin.getServer().getTPS();
        sender.sendMessage(MINI_MESSAGE.deserialize(
                "<gold>GameCore status</gold>"
                        + "\n<gray>Schema version: <white><schema></white>"
                        + "\n<gray>Database: <db>"
                        + "\n<gray>TPS (1m/5m/15m): <white><tps></white>"
                        + "\n<gray>Players online: <white><players></white>"
                        + "\n<gray>Auto-sell: <autosell>",
                Placeholder.unparsed("schema", Integer.toString(Migrations.all().size())),
                Placeholder.parsed("db", database.isFailed() ? "<red>failed" : "<green>ok"),
                Placeholder.unparsed("tps", String.format(Locale.ROOT, "%.1f / %.1f / %.1f", tps[0], tps[1], tps[2])),
                Placeholder.unparsed("players", Integer.toString(plugin.getServer().getOnlinePlayers().size())),
                Placeholder.parsed("autosell", autoSell.stopped() ? "<red>STOPPED" : "<green>running")));
        return Command.SINGLE_SUCCESS;
    }

    private int autoSellStatus(CommandSender sender) {
        sender.sendMessage(MINI_MESSAGE.deserialize(autoSell.stopped()
                ? "<red>Auto-Sell Terminals are stopped.</red> <gray>/gcadmin autosell resume to restart them."
                : "<green>Auto-Sell Terminals are running.</green> <gray>/gcadmin autosell stop for an emergency stop."));
        return Command.SINGLE_SUCCESS;
    }

    private int setAutoSell(CommandSender sender, boolean stop) {
        if (autoSell.stopped() == stop) {
            return autoSellStatus(sender);
        }
        // Takes effect at once; the event makes it survive a restart. If the event cannot be stored,
        // the admin is told, since the state would be lost on restart.
        autoSell.set(stop);
        String action = stop ? AdminAudit.AUTOSELL_STOP : AdminAudit.AUTOSELL_RESUME;
        plugin.getLogger().warning("Auto-Sell Terminals " + (stop ? "stopped" : "resumed") + " by " + sender.getName());
        whenDone(sender, audit.record(actorOf(sender), action, "by " + sender.getName()), event ->
                MINI_MESSAGE.deserialize(stop
                        ? "<red>Auto-Sell Terminals stopped.</red> <gray>Reserved sales still finish; no new sales start."
                        : "<green>Auto-Sell Terminals resumed.</green> <gray>Sales start again on the next cycle."));
        return Command.SINGLE_SUCCESS;
    }

    private int grantOrTake(CommandSender sender, String name, String amountText, boolean grant) {
        Money amount;
        try {
            amount = Money.parse(amountText);
        } catch (IllegalArgumentException e) {
            sender.sendMessage(MINI_MESSAGE.deserialize("<red>Amount must be coins with at most two decimals, like 100 or 12.50."));
            return 0;
        }
        if (amount.isZero()) {
            sender.sendMessage(MINI_MESSAGE.deserialize("<red>Amount must be more than 0."));
            return 0;
        }
        OfflinePlayer target = plugin.getServer().getOfflinePlayerIfCached(name);
        if (target == null) {
            sender.sendMessage(MINI_MESSAGE.deserialize("<red>No player with that name has played on this server."));
            return 0;
        }
        UUID id = target.getUniqueId();
        String shown = target.getName() == null ? name : target.getName();
        TransactionId tx = adminTransaction();
        CompletableFuture<WalletResult> change = grant
                ? wallets.mint(tx, id, amount, GRANT)
                : wallets.sink(tx, id, amount, TAKE);
        String action = grant ? "wallet.grant" : "wallet.take";
        String detail = (grant ? "granted " : "took ") + amount.format() + " " + (grant ? "to " : "from ")
                + shown + " (" + id + "), tx " + tx.value();
        whenDone(sender, afterDatabase(change, result -> logIfApplied(sender, result, action, detail)),
                result -> walletReply(result, shown, grant ? "Granted <amount> to <name>." : "Took <amount> from <name>."));
        return Command.SINGLE_SUCCESS;
    }

    private int reset(CommandSender sender, String name) {
        OfflinePlayer target = plugin.getServer().getOfflinePlayerIfCached(name);
        if (target == null) {
            sender.sendMessage(MINI_MESSAGE.deserialize("<red>No player with that name has played on this server."));
            return 0;
        }
        UUID id = target.getUniqueId();
        String shown = target.getName() == null ? name : target.getName();
        CompletableFuture<WalletResult> change = afterDatabase(wallets.wallet(id), wallet -> {
            if (wallet.isEmpty()) {
                return CompletableFuture.completedFuture((WalletResult) null);
            }
            Money balance = wallet.get().balance();
            if (balance.isZero()) {
                return CompletableFuture.completedFuture((WalletResult) null);
            }
            // If someone pays in between, the sink is for the balance read here; run reset again.
            TransactionId tx = adminTransaction();
            return afterDatabase(wallets.sink(tx, id, balance, RESET), result -> logIfApplied(sender, result,
                    "wallet.reset", "reset " + shown + " (" + id + ") from " + balance.format() + ", tx " + tx.value()));
        });
        whenDone(sender, change, result -> result == null
                ? MINI_MESSAGE.deserialize("<yellow><name> has no wallet or it is already empty.", Placeholder.unparsed("name", shown))
                : walletReply(result, shown, "Reset <name>: took <amount>."));
        return Command.SINGLE_SUCCESS;
    }

    private int transaction(CommandSender sender, String idText) {
        TransactionId id;
        try {
            id = TransactionId.of(idText.trim());
        } catch (IllegalArgumentException e) {
            sender.sendMessage(MINI_MESSAGE.deserialize("<red>Not a transaction ID that can be looked up here."));
            return 0;
        }
        whenDone(sender, wallets.findTransaction(id), found -> found
                .map(AdminCommand::entryText)
                .orElse(MINI_MESSAGE.deserialize("<yellow>No ledger entry with that transaction ID.")));
        return Command.SINGLE_SUCCESS;
    }

    private int log(CommandSender sender, int count) {
        whenDone(sender, audit.recent(count), events -> {
            if (events.isEmpty()) {
                return MINI_MESSAGE.deserialize("<yellow>No admin events yet.");
            }
            StringBuilder text = new StringBuilder("<gold>Admin events</gold> <dark_gray>(newest first)");
            for (AdminEvent event : events) {
                text.append("\n<gray>#").append(event.id()).append(' ')
                        .append(escape(Instant.ofEpochMilli(event.createdAt()).toString())).append(" <white>")
                        .append(escape(event.action())).append("</white> ").append(escape(event.detail()));
            }
            return MINI_MESSAGE.deserialize(text.toString());
        });
        return Command.SINGLE_SUCCESS;
    }

    private int market(CommandSender sender) {
        List<MarketResource> bought = Arrays.stream(MarketResource.values())
                .filter(resource -> marketSettings.curve(resource).isPresent()).toList();
        if (bought.isEmpty()) {
            sender.sendMessage(MINI_MESSAGE.deserialize("<yellow>No resource has a price curve; the server buys nothing."));
            return Command.SINGLE_SUCCESS;
        }
        List<CompletableFuture<Long>> volumes = bought.stream().map(marketSupply::recentVolume).toList();
        whenDone(sender, CompletableFuture.allOf(volumes.toArray(CompletableFuture[]::new)), ignored -> {
            StringBuilder text = new StringBuilder("<gold>Market inputs</gold> <dark_gray>(V = raw items bought by the server"
                    + " in the last 24h; prices in coins per raw item)");
            for (int i = 0; i < bought.size(); i++) {
                MarketResource resource = bought.get(i);
                PriceCurve curve = marketSettings.curve(resource).orElseThrow();
                long volume = volumes.get(i).join();
                text.append("\n<white>").append(resource.code()).append("</white> <gray>V=<white>").append(volume)
                        .append("</white> T=").append(curve.threshold())
                        .append(" B=").append(coins(curve.basePrice()))
                        .append(" L=").append(coins(curve.floorPrice()))
                        .append(" H=").append(coins(curve.ceilingPrice()))
                        .append(" now=<white>").append(coins(curve.priceAt(volume))).append("</white>");
            }
            return MINI_MESSAGE.deserialize(text.toString());
        });
        return Command.SINGLE_SUCCESS;
    }

    /** Minor units with fractions as coins, 4 decimal places. */
    static String coins(BigDecimal minor) {
        return minor.movePointLeft(2).setScale(4, RoundingMode.HALF_UP).toPlainString();
    }

    private int terminal(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MINI_MESSAGE.deserialize("<red>Look at a terminal in game to inspect it."));
            return 0;
        }
        Block block = player.getTargetBlockExact(6);
        if (block == null) {
            player.sendMessage(MINI_MESSAGE.deserialize("<yellow>Look at an Auto-Sell Terminal within 6 blocks."));
            return 0;
        }
        player.sendMessage(terminals.describe(block));
        return Command.SINGLE_SUCCESS;
    }

    private int claimExpireIn(CommandSender sender, int seconds) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MINI_MESSAGE.deserialize("<red>Stand in the claim in game to change its expiry."));
            return 0;
        }
        Location here = player.getLocation();
        long now = System.currentTimeMillis();
        ActiveClaim active = claims.index().at(here.getWorld().getUID(), here.getBlockX(), here.getBlockZ(), now).orElse(null);
        if (active == null) {
            player.sendMessage(MINI_MESSAGE.deserialize("<yellow>You are not standing in an active claim."));
            return 0;
        }
        Claim claim = active.claim();
        long newExpiry = now + seconds * 1000L;
        String detail = "claim " + claim.claimId() + " of " + claim.owner() + " expiry "
                + Instant.ofEpochMilli(claim.expiresAt()) + " -> " + Instant.ofEpochMilli(newExpiry) + " (test)";
        whenDone(sender, afterDatabase(claims.adminSetExpiry(claim.claimId(), newExpiry), moved -> {
            if (moved.isEmpty()) {
                return CompletableFuture.completedFuture(moved);
            }
            plugin.getLogger().warning("Admin " + sender.getName() + " moved the expiry of " + detail);
            return audit.record(actorOf(sender), "claim.expiry", detail).thenApply(event -> moved);
        }), moved -> moved.isEmpty()
                ? MINI_MESSAGE.deserialize("<yellow>That claim is no longer active.")
                : MINI_MESSAGE.deserialize("<green>This claim now expires at <at> (in <s> s).</green> <gray>Warnings, expiry"
                        + " and the 30-minute lockout follow the new time.",
                Placeholder.unparsed("at", Instant.ofEpochMilli(newExpiry).toString()),
                Placeholder.unparsed("s", Integer.toString(seconds))));
        return Command.SINGLE_SUCCESS;
    }

    /**
     * Runs {@code next} once {@code work} is done, off the database thread. Database futures
     * complete on the database thread, and the database refuses work submitted from there
     * ("Already on the database thread"), so a plain {@code thenCompose} that writes the admin
     * event, or reads before a write, failed after the change itself had already been made.
     */
    static <T, U> CompletableFuture<U> afterDatabase(CompletableFuture<T> work,
                                                    Function<? super T, ? extends CompletableFuture<U>> next) {
        return work.thenComposeAsync(next);
    }

    private CompletableFuture<WalletResult> logIfApplied(CommandSender sender, WalletResult result, String action,
                                                         String detail) {
        if (!(result instanceof WalletResult.Applied)) {
            return CompletableFuture.completedFuture(result);
        }
        plugin.getLogger().info("Admin " + sender.getName() + ": " + detail);
        return audit.record(actorOf(sender), action, detail).thenApply(event -> result);
    }

    /**
     * @param template MiniMessage with {@code <amount>}, {@code <name>} and {@code <balance>}, for
     *                 example {@code "Granted <amount> to <name>."}
     */
    static Component walletReply(WalletResult result, String name, String template) {
        return switch (result) {
            case WalletResult.Applied applied -> {
                LedgerEntry entry = applied.entry();
                long after = entry.toBalanceAfter().orElse(entry.fromBalanceAfter().orElse(0));
                yield MINI_MESSAGE.deserialize("<green>" + template + " New balance: <balance>."
                                + " <dark_gray>tx <tx></dark_gray>",
                        Placeholder.unparsed("tx", entry.transactionId().value()),
                        Placeholder.unparsed("amount", entry.amount().format()),
                        Placeholder.unparsed("name", name),
                        Placeholder.unparsed("balance", Money.ofMinor(after).format()));
            }
            case WalletResult.AlreadyApplied ignored -> MINI_MESSAGE.deserialize("<yellow>That change was already applied.");
            case WalletResult.Rejected rejected -> MINI_MESSAGE.deserialize("<red>Refused: <reason>.",
                    Placeholder.unparsed("reason", switch (rejected.reason()) {
                        case INSUFFICIENT_FUNDS -> "the wallet does not have that much";
                        case NO_WALLET, UNKNOWN_PLAYER -> "that player has no wallet";
                        case BALANCE_LIMIT -> "the balance would go over the limit";
                        default -> rejected.reason().name().toLowerCase(Locale.ROOT);
                    }));
        };
    }

    static Component entryText(LedgerEntry entry) {
        return MINI_MESSAGE.deserialize("<gold>Transaction <id></gold>"
                        + "\n<gray>Type: <white><type></white>  Amount: <white><amount></white>  Reason: <white><reason></white>"
                        + "\n<gray>From: <white><from></white>  To: <white><to></white>"
                        + "\n<gray>At: <white><at></white>  Entry: <white>#<entry></white>",
                Placeholder.unparsed("id", entry.transactionId().value()),
                Placeholder.unparsed("type", entry.type().code()),
                Placeholder.unparsed("amount", entry.amount().format()),
                Placeholder.unparsed("reason", entry.reason().code()),
                Placeholder.unparsed("from", entry.from().map(UUID::toString).orElse("-")),
                Placeholder.unparsed("to", entry.to().map(UUID::toString).orElse("-")),
                Placeholder.unparsed("at", Instant.ofEpochMilli(entry.createdAt()).toString()),
                Placeholder.unparsed("entry", Long.toString(entry.entryId())));
    }

    static TransactionId adminTransaction() {
        return TransactionId.of("admin:" + UUID.randomUUID());
    }

    private static UUID actorOf(CommandSender sender) {
        return sender instanceof Player player ? player.getUniqueId() : null;
    }

    private static String escape(String text) {
        return MINI_MESSAGE.escapeTags(text);
    }

    /** Replies on the main thread once the work is done; a failure is logged and reported. */
    private <T> void whenDone(CommandSender sender, CompletableFuture<T> work, Function<T, Component> reply) {
        work.whenComplete((value, failure) -> {
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (failure != null) {
                        plugin.getLogger().log(Level.WARNING, "/" + NAME + " failed", failure);
                        sender.sendMessage(MINI_MESSAGE.deserialize("<red>That did not work; see the server log."));
                    } else {
                        sender.sendMessage(reply.apply(value));
                    }
                });
            } catch (RuntimeException e) {
                // The plugin is shutting down; nobody is left to reply to.
            }
        });
    }
}
