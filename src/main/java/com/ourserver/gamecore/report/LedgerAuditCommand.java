package com.ourserver.gamecore.report;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.economy.AuditReport;
import com.ourserver.gamecore.economy.LedgerAudit;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Objects;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

/**
 * {@code /gcaudit}: runs the ledger audit that checks every wallet against the ledger (GDD 1 pass
 * condition: no money duplication, wallets match after a restart; GDD 7.3). Admins only. One audit
 * at a time, because it reads every wallet and entry and other database work waits behind it. The
 * verdict also goes to the server log, as a WARNING when something does not add up. Nothing is
 * repaired.
 */
public final class LedgerAuditCommand {

    public static final String NAME = "gcaudit";
    public static final String PERMISSION = "gamecore.admin";
    public static final String DESCRIPTION = "Checks that every wallet matches the ledger";
    /** Mismatches shown in chat per list; the counts are always complete. */
    static final int SHOWN = 5;

    private final LedgerAudit audit;
    private final Plugin plugin;
    private final AtomicBoolean running = new AtomicBoolean();

    public LedgerAuditCommand(LedgerAudit audit, Plugin plugin) {
        this.audit = Objects.requireNonNull(audit, "audit");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> run(context.getSource().getSender()))
                .build();
    }

    private int run(CommandSender sender) {
        if (!running.compareAndSet(false, true)) {
            sender.sendMessage(Component.text("An audit is already running.", NamedTextColor.YELLOW));
            return 0;
        }
        sender.sendMessage(Component.text("Auditing every wallet against the ledger...", NamedTextColor.GRAY));
        UUID player = sender instanceof Player p ? p.getUniqueId() : null;
        try {
            audit.run().whenComplete((report, failure) -> {
                try {
                    plugin.getServer().getScheduler().runTask(plugin, () -> finish(sender, player, report, failure));
                } catch (RuntimeException e) {
                    running.set(false);
                }
            });
        } catch (RuntimeException e) {
            running.set(false);
            throw e;
        }
        return Command.SINGLE_SUCCESS;
    }

    private void finish(CommandSender sender, UUID player, AuditReport report, Throwable failure) {
        running.set(false);
        if (failure != null) {
            plugin.getLogger().log(Level.WARNING, "/" + NAME + " could not read the ledger", failure);
        } else if (report.passed()) {
            plugin.getLogger().info("Ledger audit: " + summary(report));
        } else {
            plugin.getLogger().warning("Ledger audit: " + summary(report));
        }
        if (player != null && plugin.getServer().getPlayer(player) == null) {
            return;
        }
        sender.sendMessage(failure != null
                ? Component.text("Could not read the ledger. See the server log.", NamedTextColor.RED)
                : report(report));
    }

    /** One line for the server log. */
    static String summary(AuditReport report) {
        return report.result() + ": " + report.walletCount() + " wallet(s), " + report.entryCount() + " entr"
                + (report.entryCount() == 1 ? "y" : "ies") + "; balances " + coins(report.supply().walletTotalMinor())
                + " vs ledger " + coins(report.supply().ledgerSupplyMinor()) + "; " + report.walletMismatchCount()
                + " balance mismatch(es), " + report.balanceAfterMismatchCount() + " recorded-balance mismatch(es), "
                + report.unverifiableWalletCount() + " unverifiable";
    }

    static Component report(AuditReport report) {
        NamedTextColor verdictColor = switch (report.result()) {
            case PASS -> NamedTextColor.GREEN;
            case MISMATCH -> NamedTextColor.RED;
            case UNVERIFIABLE -> NamedTextColor.YELLOW;
        };
        Component text = Component.text("Ledger audit: ", NamedTextColor.GOLD)
                .append(Component.text(switch (report.result()) {
                    case PASS -> "every wallet matches the ledger";
                    case MISMATCH -> "something does not add up";
                    case UNVERIFIABLE -> "some sums were too large to check";
                }, verdictColor));
        text = line(text, "Read " + report.walletCount() + " wallet(s) and " + report.entryCount() + " ledger entr"
                + (report.entryCount() == 1 ? "y" : "ies") + ". Nothing was changed.");
        text = line(text, "All balances " + coins(report.supply().walletTotalMinor()) + " coins; ledger says "
                + coins(report.supply().ledgerSupplyMinor()) + " (created minus removed): " + report.supply().result());
        text = line(text, "Balance vs own entries: " + report.walletMismatchCount() + " mismatch(es)");
        int shown = 0;
        for (AuditReport.WalletMismatch mismatch : report.walletMismatches()) {
            if (shown++ == SHOWN) {
                break;
            }
            text = line(text, "  " + mismatch.owner() + (mismatch.walletExists() ? "" : " (no wallet)") + ": balance "
                    + coins(mismatch.balanceMinor()) + ", entries add up to " + coins(mismatch.ledgerNetMinor()));
        }
        text = line(text, "Latest entry vs balance: " + report.balanceAfterMismatchCount() + " mismatch(es)");
        shown = 0;
        for (AuditReport.BalanceAfterMismatch mismatch : report.balanceAfterMismatches()) {
            if (shown++ == SHOWN) {
                break;
            }
            text = line(text, "  " + mismatch.owner() + ": entry " + mismatch.entryId() + " recorded "
                    + coins(mismatch.recordedBalanceMinor()) + ", balance is " + coins(mismatch.balanceMinor()));
        }
        if (report.unverifiableWalletCount() > 0) {
            text = line(text, "Wallets too large to add up: " + report.unverifiableWalletCount());
        }
        return text;
    }

    private static Component line(Component text, String line) {
        return text.appendNewline().append(Component.text(line, NamedTextColor.GRAY));
    }

    private static String coins(OptionalLong minor) {
        return minor.isPresent() ? coins(minor.getAsLong()) : "(too large)";
    }

    // Not Money.format(): a mismatch can be negative or above Money's limit, and must still be shown.
    static String coins(long minor) {
        long cents = Math.abs(minor % 100);
        long whole = Math.abs(minor / 100);
        return (minor < 0 ? "-" : "") + whole + "." + (cents < 10 ? "0" : "") + cents;
    }
}
