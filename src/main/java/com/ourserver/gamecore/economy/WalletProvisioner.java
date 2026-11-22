package com.ourserver.gamecore.economy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * The {@link WalletProvisioning} GameCore runs with: at a player's first login, creates their wallet
 * and pays the configured starting balance as one MINT entry, all on the caller's connection and
 * inside the caller's transaction.
 *
 * <p>The grant is paid only by the call that created the wallet. A wallet that already exists is
 * returned as it is, so changing the starting balance later never pays existing wallets.
 */
final class WalletProvisioner implements WalletProvisioning {

    // The account check reads identity's table directly: identity offers no lookup on a caller's
    // connection, and economy may not reach into its package. The UUID is stored as UUID.toString().
    private static final String PLAYER_EXISTS = "SELECT 1 FROM players WHERE player_uuid = ?";

    private final Money startingBalance;
    private final WalletRepository wallets;
    private final LedgerRepository ledger;

    WalletProvisioner(EconomySettings settings) {
        this(settings, new SqliteWalletRepository(), new SqliteLedgerRepository());
    }

    WalletProvisioner(EconomySettings settings, WalletRepository wallets, LedgerRepository ledger) {
        this.startingBalance = Objects.requireNonNull(settings, "settings").startingBalance();
        this.wallets = Objects.requireNonNull(wallets, "wallets");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
    }

    /**
     * @throws IllegalStateException if the new wallet's grant ID is already in the ledger, or the
     *                               grant does not fit; the caller's transaction is rolled back
     */
    @Override
    public Provisioned ensureWallet(Connection connection, UUID owner, long now) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(owner, "owner");
        if (!playerExists(connection, owner)) {
            return new Provisioned.UnknownPlayer();
        }
        if (!wallets.insertIfAbsent(connection, owner, now)) {
            return new Provisioned.Existing(wallets.find(connection, owner).orElseThrow(() ->
                    new IllegalStateException("Wallet " + owner + " exists but could not be read back")));
        }

        // This call created the wallet, empty. Its grant ID cannot be in the ledger unless the
        // wallet was removed and made again, which the foreign keys should prevent. Paying again
        // would hide that, so the whole transaction is rolled back instead.
        TransactionId grantId = TransactionId.walletInit(owner);
        Optional<LedgerEntry> earlier = ledger.findByTransactionId(connection, grantId);
        if (earlier.isPresent()) {
            throw new IllegalStateException("Wallet " + owner + " was just created, but its initial grant "
                    + grantId + " is already in the ledger (entry " + earlier.get().entryId() + ")");
        }

        Optional<LedgerEntry> grant = Optional.empty();
        if (!startingBalance.isZero()) {
            if (!wallets.credit(connection, owner, startingBalance, now)) {
                throw new IllegalStateException("Initial grant of " + startingBalance.minor()
                        + " minor did not fit new wallet " + owner);
            }
            grant = Optional.of(ledger.insert(connection, new NewLedgerEntry(grantId, LedgerEntryType.MINT,
                    Optional.empty(), Optional.of(owner), startingBalance, Reason.WALLET_INITIAL,
                    OptionalLong.empty(), OptionalLong.of(startingBalance.minor()), now)));
        }
        Wallet wallet = wallets.find(connection, owner).orElseThrow(() ->
                new IllegalStateException("Wallet " + owner + " was created but could not be read back"));
        return new Provisioned.Created(wallet, grant);
    }

    @Override
    public Lookup findWallet(Connection connection, UUID owner) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(owner, "owner");
        Optional<Wallet> wallet = wallets.find(connection, owner);
        if (wallet.isPresent()) {
            return new Lookup.Found(wallet.get());
        }
        return playerExists(connection, owner) ? new Lookup.NoWallet() : new Lookup.UnknownPlayer();
    }

    private static boolean playerExists(Connection connection, UUID owner) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(PLAYER_EXISTS)) {
            statement.setString(1, owner.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }
}
