package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.database.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;

/**
 * Checks that the wallets and the ledger agree, without changing either (docs/economy.md, design
 * section 10). It never repairs anything; what it finds is only reported.
 *
 * <ol>
 *   <li>Per wallet: the balance equals what its entries paid in minus what they paid out.</li>
 *   <li>Per wallet with entries: its latest entry records the current balance for it.</li>
 *   <li>In total: all balances equal the money entries without a payer created minus the money
 *       entries without a receiver removed. This goes by each entry's shape, not its type name, so
 *       types added later are counted the same way.</li>
 *   <li>For reporting: the count and sum of starting balance grants, and entries per type code.</li>
 * </ol>
 *
 * <p>Sums are added up in Java with exact arithmetic, never with SQL {@code sum()}, which fails on
 * overflow. A sum that does not fit in a long makes its check UNVERIFIABLE instead of giving a
 * wrong number.
 *
 * <p>The audit is one read-only piece of work on the database thread, so it sees one consistent
 * state of both tables. It reads every wallet and every entry, and other database work waits
 * behind it: on a large database, run it when the server is quiet. Not run at startup.
 */
public final class LedgerAudit {

    private static final String SELECT_WALLETS = "SELECT player_uuid, balance_minor FROM wallets";

    private static final String SELECT_ENTRIES = "SELECT entry_id, type, from_uuid, to_uuid, amount_minor, reason,"
            + " from_balance_after, to_balance_after FROM ledger_entries ORDER BY entry_id";

    private final DatabaseManager database;

    public LedgerAudit(DatabaseManager database) {
        this.database = Objects.requireNonNull(database, "database");
    }

    /**
     * Queues the audit. Do not call this from the database thread.
     *
     * @return the report. Fails with the database's exceptions if the tables cannot be read
     *     ({@code DatabaseException}, or {@link IllegalStateException} if the database is closed or
     *     FAILED); a failed read is never reported as a result
     */
    public CompletableFuture<AuditReport> run() {
        return database.submit(LedgerAudit::audit);
    }

    static AuditReport audit(Connection connection) throws SQLException {
        Map<String, Account> accounts = new LinkedHashMap<>();
        Total walletTotal = new Total();
        try (PreparedStatement statement = connection.prepareStatement(SELECT_WALLETS);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                long balance = result.getLong("balance_minor");
                accounts.put(result.getString("player_uuid"), new Account(true, balance));
                walletTotal.add(balance);
            }
        }
        long walletCount = accounts.size();

        long entryCount = 0;
        Total supply = new Total();
        long grantCount = 0;
        Total grantTotal = new Total();
        Map<String, Long> countsByType = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(SELECT_ENTRIES);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                entryCount++;
                long entryId = result.getLong("entry_id");
                String type = result.getString("type");
                String from = result.getString("from_uuid");
                String to = result.getString("to_uuid");
                long amount = result.getLong("amount_minor");
                countsByType.merge(type, 1L, Long::sum);
                if (from == null) {
                    supply.add(amount);
                } else {
                    accounts.computeIfAbsent(from, owner -> new Account(false, 0))
                            .pay(amount, entryId, result.getLong("from_balance_after"));
                }
                if (to == null) {
                    supply.subtract(amount);
                } else {
                    accounts.computeIfAbsent(to, owner -> new Account(false, 0))
                            .receive(amount, entryId, result.getLong("to_balance_after"));
                }
                if (from == null && LedgerEntryType.MINT.code().equals(type)
                        && Reason.WALLET_INITIAL.code().equals(result.getString("reason"))) {
                    grantCount++;
                    grantTotal.add(amount);
                }
            }
        }

        List<AuditReport.WalletMismatch> walletMismatches = new ArrayList<>();
        long walletMismatchCount = 0;
        List<AuditReport.BalanceAfterMismatch> balanceAfterMismatches = new ArrayList<>();
        long balanceAfterMismatchCount = 0;
        long unverifiableWallets = 0;
        for (Map.Entry<String, Account> entry : accounts.entrySet()) {
            Account account = entry.getValue();
            if (account.net.overflowed) {
                unverifiableWallets++;
            } else if (!account.exists || account.net.value != account.balance) {
                walletMismatchCount++;
                if (walletMismatches.size() < AuditReport.MAX_LISTED) {
                    walletMismatches.add(new AuditReport.WalletMismatch(entry.getKey(), account.exists,
                            account.balance, account.net.value));
                }
            }
            if (account.exists && account.latestEntryId > 0 && account.latestBalanceAfter != account.balance) {
                balanceAfterMismatchCount++;
                if (balanceAfterMismatches.size() < AuditReport.MAX_LISTED) {
                    balanceAfterMismatches.add(new AuditReport.BalanceAfterMismatch(entry.getKey(),
                            account.latestEntryId, account.latestBalanceAfter, account.balance));
                }
            }
        }

        AuditReport.Result supplyResult;
        if (walletTotal.overflowed || supply.overflowed) {
            supplyResult = AuditReport.Result.UNVERIFIABLE;
        } else {
            supplyResult = walletTotal.value == supply.value ? AuditReport.Result.PASS : AuditReport.Result.MISMATCH;
        }

        AuditReport.Result overall;
        if (walletMismatchCount > 0 || balanceAfterMismatchCount > 0 || supplyResult == AuditReport.Result.MISMATCH) {
            overall = AuditReport.Result.MISMATCH;
        } else if (unverifiableWallets > 0 || supplyResult == AuditReport.Result.UNVERIFIABLE) {
            overall = AuditReport.Result.UNVERIFIABLE;
        } else {
            overall = AuditReport.Result.PASS;
        }

        return new AuditReport(overall, walletCount, entryCount, walletMismatches, walletMismatchCount,
                balanceAfterMismatches, balanceAfterMismatchCount, unverifiableWallets,
                new AuditReport.Supply(supplyResult, walletTotal.asOptional(), supply.asOptional()),
                new AuditReport.InitialGrants(grantCount, grantTotal.asOptional()), countsByType);
    }

    // A running sum that remembers, instead of wrapping, when it no longer fits in a long.
    private static final class Total {
        long value;
        boolean overflowed;

        void add(long amount) {
            if (!overflowed) {
                try {
                    value = Math.addExact(value, amount);
                } catch (ArithmeticException e) {
                    overflowed = true;
                }
            }
        }

        void subtract(long amount) {
            if (!overflowed) {
                try {
                    value = Math.subtractExact(value, amount);
                } catch (ArithmeticException e) {
                    overflowed = true;
                }
            }
        }

        OptionalLong asOptional() {
            return overflowed ? OptionalLong.empty() : OptionalLong.of(value);
        }
    }

    // One wallet as the audit sees it: its stored balance and what its entries add up to.
    private static final class Account {
        final boolean exists;
        final long balance;
        final Total net = new Total();
        long latestEntryId;
        long latestBalanceAfter;

        Account(boolean exists, long balance) {
            this.exists = exists;
            this.balance = balance;
        }

        // Entries arrive in entry_id order, so the last one seen is the latest.
        void pay(long amount, long entryId, long balanceAfter) {
            net.subtract(amount);
            latestEntryId = entryId;
            latestBalanceAfter = balanceAfter;
        }

        void receive(long amount, long entryId, long balanceAfter) {
            net.add(amount);
            latestEntryId = entryId;
            latestBalanceAfter = balanceAfter;
        }
    }
}
