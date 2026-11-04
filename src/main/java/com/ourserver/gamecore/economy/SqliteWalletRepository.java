package com.ourserver.gamecore.economy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * {@link WalletRepository} on the {@code wallets} table (migration V2). Every method is one
 * statement on the caller's connection; none begins, commits or rolls back a transaction.
 */
final class SqliteWalletRepository implements WalletRepository {

    private static final String SELECT_COLUMNS = "SELECT player_uuid, balance_minor, created_at, updated_at FROM wallets";

    private static final String FIND = SELECT_COLUMNS + " WHERE player_uuid = ?";

    // A new wallet is always empty; money only ever arrives through a ledger entry.
    private static final String INSERT_IF_ABSENT = "INSERT INTO wallets"
            + " (player_uuid, balance_minor, created_at, updated_at) VALUES (?, 0, ?, ?)"
            + " ON CONFLICT (player_uuid) DO NOTHING";

    // The WHERE clauses make the limits part of the update itself: nothing changes unless the
    // balance covers the debit, or the credit stays within the maximum. updated_at never goes back.
    private static final String DEBIT = "UPDATE wallets SET balance_minor = balance_minor - ?,"
            + " updated_at = max(updated_at, ?) WHERE player_uuid = ? AND balance_minor >= ?";

    private static final String CREDIT = "UPDATE wallets SET balance_minor = balance_minor + ?,"
            + " updated_at = max(updated_at, ?) WHERE player_uuid = ? AND balance_minor <= ?";

    @Override
    public boolean insertIfAbsent(Connection connection, UUID owner, long now) throws SQLException {
        Objects.requireNonNull(owner, "owner");
        try (PreparedStatement statement = connection.prepareStatement(INSERT_IF_ABSENT)) {
            statement.setString(1, owner.toString());
            statement.setLong(2, now);
            statement.setLong(3, now);
            return statement.executeUpdate() == 1;
        }
    }

    @Override
    public Optional<Wallet> find(Connection connection, UUID owner) throws SQLException {
        Objects.requireNonNull(owner, "owner");
        try (PreparedStatement statement = connection.prepareStatement(FIND)) {
            statement.setString(1, owner.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? Optional.of(readWallet(result)) : Optional.empty();
            }
        }
    }

    @Override
    public boolean debit(Connection connection, UUID owner, Money amount, long now) throws SQLException {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(amount, "amount");
        try (PreparedStatement statement = connection.prepareStatement(DEBIT)) {
            statement.setLong(1, amount.minor());
            statement.setLong(2, now);
            statement.setString(3, owner.toString());
            statement.setLong(4, amount.minor());
            return statement.executeUpdate() == 1;
        }
    }

    @Override
    public boolean credit(Connection connection, UUID owner, Money amount, long now) throws SQLException {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(amount, "amount");
        try (PreparedStatement statement = connection.prepareStatement(CREDIT)) {
            statement.setLong(1, amount.minor());
            statement.setLong(2, now);
            statement.setString(3, owner.toString());
            statement.setLong(4, Money.MAX_MINOR - amount.minor());
            return statement.executeUpdate() == 1;
        }
    }

    /**
     * Reads the current row of a query that selects the wallet columns. A row the table
     * constraints should have prevented is reported as an {@link SQLException}.
     */
    static Wallet readWallet(ResultSet result) throws SQLException {
        String storedOwner = result.getString("player_uuid");
        try {
            return new Wallet(SqliteLedgerRepository.readUuid(storedOwner, "player_uuid"),
                    Money.ofMinor(SqliteLedgerRepository.readLong(result, "balance_minor")),
                    SqliteLedgerRepository.readLong(result, "created_at"),
                    SqliteLedgerRepository.readLong(result, "updated_at"));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new SQLException("Corrupt wallets row (player_uuid " + storedOwner + "): " + e.getMessage(), e);
        }
    }
}
