package com.ourserver.gamecore.economy;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Makes sure a player has a wallet, creating it (and paying the initial grant) the first time.
 * The wallet service calls it for every wallet a transaction touches, and the login participant
 * for every login. {@link WalletProvisioner} is the implementation GameCore runs with.
 *
 * <p>Contract for implementations:
 * <ul>
 *   <li>Runs on the database thread inside the caller's transaction, on the caller's connection.
 *       It never begins, commits or rolls back a transaction, so if the caller's transaction is
 *       rolled back, the new wallet and its initial grant are rolled back with it.</li>
 *   <li>A UUID without a player account gets no wallet: {@link Provisioned.UnknownPlayer}.</li>
 *   <li>An existing wallet is returned as {@link Provisioned.Existing} and never gets a grant again.</li>
 *   <li>A new wallet is created empty; if the initial grant is above zero it is paid as one MINT
 *       entry with the ID {@code TransactionId.walletInit(owner)}, in the same transaction.
 *       {@link Provisioned.Created#wallet()} is the wallet after that grant.</li>
 *   <li>Throwing rolls the caller's whole transaction back.</li>
 * </ul>
 */
interface WalletProvisioning {

    Provisioned ensureWallet(Connection connection, UUID owner, long now) throws SQLException;

    /** What {@link #ensureWallet} found or did. */
    sealed interface Provisioned permits Provisioned.Existing, Provisioned.Created, Provisioned.UnknownPlayer {

        /** The wallet was already there; nothing changed. */
        record Existing(Wallet wallet) implements Provisioned {

            public Existing {
                Objects.requireNonNull(wallet, "wallet");
            }
        }

        /**
         * The wallet was created by this call.
         *
         * @param wallet       the wallet after the initial grant, if any
         * @param initialGrant the grant's ledger entry; empty when the configured grant is zero
         */
        record Created(Wallet wallet, Optional<LedgerEntry> initialGrant) implements Provisioned {

            public Created {
                Objects.requireNonNull(wallet, "wallet");
                Objects.requireNonNull(initialGrant, "initialGrant");
            }
        }

        /** No player account has this UUID; no wallet was created. */
        record UnknownPlayer() implements Provisioned {
        }
    }
}
