package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.identity.LoginParticipant;
import com.ourserver.gamecore.identity.PlayerAccount;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

/**
 * Makes sure every player who logs in has a wallet, in the login's own transaction: the first
 * login creates it and pays the starting balance through the same {@link WalletProvisioning} the
 * wallet service uses, later logins find it and pay nothing.
 *
 * <p>Anything that goes wrong is thrown, so the login transaction rolls back (the account record
 * included) and the player is refused. Not wired into the login flow yet.
 */
final class WalletLoginParticipant implements LoginParticipant {

    private final WalletProvisioning provisioning;

    WalletLoginParticipant(WalletProvisioning provisioning) {
        this.provisioning = Objects.requireNonNull(provisioning, "provisioning");
    }

    /**
     * @throws IllegalStateException if no account is stored for the player, which the login has
     *                               just recorded, or if provisioning finds the wallet inconsistent
     */
    @Override
    public void onLogin(Connection connection, PlayerAccount account, boolean newAccount) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(account, "account");
        // The login time recorded on the account is also the wallet's creation time.
        switch (provisioning.ensureWallet(connection, account.id(), account.lastSeenAt())) {
            case WalletProvisioning.Provisioned.Existing existing -> {
            }
            case WalletProvisioning.Provisioned.Created created -> {
            }
            case WalletProvisioning.Provisioned.UnknownPlayer unknown -> throw new IllegalStateException(
                    "Login of " + account.id() + " found no stored player account to give a wallet");
        }
    }
}
