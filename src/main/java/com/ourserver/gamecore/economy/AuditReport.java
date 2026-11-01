package com.ourserver.gamecore.economy;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;

/**
 * What {@link LedgerAudit} found. Read-only data; nothing was repaired.
 *
 * <p>Wallet owners are the stored {@code player_uuid} text, unparsed, so a damaged value can still
 * be reported. Mismatch lists hold at most {@value #MAX_LISTED} items each; the counts are complete.
 *
 * @param result                      the overall verdict
 * @param walletCount                 wallets read
 * @param entryCount                  ledger entries read
 * @param walletMismatches            wallets whose balance is not what their entries add up to
 * @param walletMismatchCount         all such wallets, listed or not
 * @param balanceAfterMismatches      wallets whose latest entry records a balance other than the current one
 * @param balanceAfterMismatchCount   all such wallets, listed or not
 * @param unverifiableWalletCount     wallets whose entries could not be added up within a long
 * @param supply                      total balances against money created minus money removed
 * @param initialGrants               the starting balance grants in the ledger
 * @param countsByType                entries per stored type code, including codes this version does not know
 */
public record AuditReport(Result result, long walletCount, long entryCount,
                          List<WalletMismatch> walletMismatches, long walletMismatchCount,
                          List<BalanceAfterMismatch> balanceAfterMismatches, long balanceAfterMismatchCount,
                          long unverifiableWalletCount, Supply supply, InitialGrants initialGrants,
                          Map<String, Long> countsByType) {

    /** Most items kept in each mismatch list. */
    public static final int MAX_LISTED = 100;

    public AuditReport {
        Objects.requireNonNull(result, "result");
        walletMismatches = List.copyOf(walletMismatches);
        balanceAfterMismatches = List.copyOf(balanceAfterMismatches);
        Objects.requireNonNull(supply, "supply");
        Objects.requireNonNull(initialGrants, "initialGrants");
        countsByType = Map.copyOf(countsByType);
    }

    /** True if every check could be done and found nothing wrong. */
    public boolean passed() {
        return result == Result.PASS;
    }

    /** A verdict. A mismatch found anywhere outranks a check that could not be completed. */
    public enum Result {
        /** Every check was done and matched. */
        PASS,
        /** At least one check found data that does not add up. */
        MISMATCH,
        /** Nothing mismatched, but at least one check overflowed a long and could not be completed. */
        UNVERIFIABLE
    }

    /**
     * @param owner         the wallet, as stored
     * @param walletExists  false if entries name a wallet the wallets table does not have
     * @param balanceMinor  the stored balance; 0 if the wallet does not exist
     * @param ledgerNetMinor what the wallet received minus what it paid, over all its entries
     */
    public record WalletMismatch(String owner, boolean walletExists, long balanceMinor, long ledgerNetMinor) {

        public WalletMismatch {
            Objects.requireNonNull(owner, "owner");
        }
    }

    /**
     * @param owner                the wallet, as stored
     * @param entryId              the wallet's latest entry
     * @param recordedBalanceMinor the balance that entry records for the wallet
     * @param balanceMinor         the wallet's stored balance
     */
    public record BalanceAfterMismatch(String owner, long entryId, long recordedBalanceMinor, long balanceMinor) {

        public BalanceAfterMismatch {
            Objects.requireNonNull(owner, "owner");
        }
    }

    /**
     * Total balances against the ledger, by shape: an entry without a payer created money, one
     * without a receiver removed it, and one with both moved it.
     *
     * @param result             PASS, MISMATCH, or UNVERIFIABLE if either total overflowed a long
     * @param walletTotalMinor   the sum of all balances; empty if it overflowed
     * @param ledgerSupplyMinor  money created minus money removed; empty if it overflowed
     */
    public record Supply(Result result, OptionalLong walletTotalMinor, OptionalLong ledgerSupplyMinor) {

        public Supply {
            Objects.requireNonNull(result, "result");
            Objects.requireNonNull(walletTotalMinor, "walletTotalMinor");
            Objects.requireNonNull(ledgerSupplyMinor, "ledgerSupplyMinor");
        }
    }

    /**
     * MINT entries with the reason {@code wallet.initial}. Reported for monitoring only; they do
     * not change the verdict.
     *
     * @param count      how many
     * @param totalMinor their sum; empty if it overflowed a long
     */
    public record InitialGrants(long count, OptionalLong totalMinor) {

        public InitialGrants {
            Objects.requireNonNull(totalMinor, "totalMinor");
        }
    }
}
