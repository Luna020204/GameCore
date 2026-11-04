package com.ourserver.gamecore.economy;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * Storage for wallets. Each method runs one SQL statement on the caller's connection, inside the
 * caller's transaction; none opens a transaction or applies business rules. Package-private: only
 * the wallet service and its helpers change balances, always together with a ledger entry.
 */
interface WalletRepository {

    /** Creates an empty wallet unless one exists. Returns true only if this call created it. */
    boolean insertIfAbsent(Connection connection, UUID owner, long now) throws SQLException;

    Optional<Wallet> find(Connection connection, UUID owner) throws SQLException;

    /** Subtracts {@code amount} only if the balance covers it. Returns true if the wallet was changed. */
    boolean debit(Connection connection, UUID owner, Money amount, long now) throws SQLException;

    /** Adds {@code amount} only if the result stays within {@link Money#MAX_MINOR}. Returns true if changed. */
    boolean credit(Connection connection, UUID owner, Money amount, long now) throws SQLException;
}
