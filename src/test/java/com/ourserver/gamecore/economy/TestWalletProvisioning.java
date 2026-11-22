package com.ourserver.gamecore.economy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A {@link WalletProvisioning} for tests that follows the contract on the real tables: a player
 * account is required, a new wallet starts empty, and a positive grant is paid as one MINT with
 * the wallet-init ID in the caller's transaction. It can also be told to fail right after the grant.
 */
class TestWalletProvisioning implements WalletProvisioning {

    private final SqliteWalletRepository wallets = new SqliteWalletRepository();
    private final SqliteLedgerRepository ledger = new SqliteLedgerRepository();
    private final Money grant;
    final AtomicBoolean failAfterGrant = new AtomicBoolean();

    TestWalletProvisioning(Money grant) {
        this.grant = grant;
    }

    @Override
    public Provisioned ensureWallet(Connection connection, UUID owner, long now) throws SQLException {
        if (!playerExists(connection, owner)) {
            return new Provisioned.UnknownPlayer();
        }
        if (!wallets.insertIfAbsent(connection, owner, now)) {
            return new Provisioned.Existing(wallets.find(connection, owner).orElseThrow());
        }
        Optional<LedgerEntry> initial = Optional.empty();
        if (!grant.isZero()) {
            if (!wallets.credit(connection, owner, grant, now)) {
                throw new IllegalStateException("Initial grant did not fit");
            }
            initial = Optional.of(ledger.insert(connection, new NewLedgerEntry(TransactionId.walletInit(owner),
                    LedgerEntryType.MINT, Optional.empty(), Optional.of(owner), grant, Reason.WALLET_INITIAL,
                    OptionalLong.empty(), OptionalLong.of(grant.minor()), now)));
        }
        if (failAfterGrant.get()) {
            throw new SQLException("provisioning fails after the grant (test)");
        }
        return new Provisioned.Created(wallets.find(connection, owner).orElseThrow(), initial);
    }

    @Override
    public Lookup findWallet(Connection connection, UUID owner) throws SQLException {
        Optional<Wallet> wallet = wallets.find(connection, owner);
        if (wallet.isPresent()) {
            return new Lookup.Found(wallet.get());
        }
        return playerExists(connection, owner) ? new Lookup.NoWallet() : new Lookup.UnknownPlayer();
    }

    private static boolean playerExists(Connection connection, UUID owner) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM players WHERE player_uuid = ?")) {
            statement.setString(1, owner.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }
}
