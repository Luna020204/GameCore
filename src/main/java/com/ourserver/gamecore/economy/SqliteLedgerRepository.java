package com.ourserver.gamecore.economy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * {@link LedgerRepository} on the {@code ledger_entries} table (migration V2). Every method runs on
 * the caller's connection; none begins, commits or rolls back a transaction. The table itself
 * refuses updates and deletes.
 */
final class SqliteLedgerRepository implements LedgerRepository {

    /** Most entries one history page returns. */
    static final int MAX_HISTORY_PAGE = 100;

    private static final String SELECT_COLUMNS = "SELECT entry_id, transaction_id, type, from_uuid, to_uuid,"
            + " amount_minor, reason, from_balance_after, to_balance_after, created_at FROM ledger_entries";

    private static final String FIND_BY_TRANSACTION_ID = SELECT_COLUMNS + " WHERE transaction_id = ?";

    private static final String INSERT = "INSERT INTO ledger_entries (transaction_id, type, from_uuid, to_uuid,"
            + " amount_minor, reason, from_balance_after, to_balance_after, created_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String HISTORY = SELECT_COLUMNS
            + " WHERE entry_id < ? AND (from_uuid = ? OR to_uuid = ?) ORDER BY entry_id DESC LIMIT ?";

    @Override
    public Optional<LedgerEntry> findByTransactionId(Connection connection, TransactionId transactionId)
            throws SQLException {
        Objects.requireNonNull(transactionId, "transactionId");
        try (PreparedStatement statement = connection.prepareStatement(FIND_BY_TRANSACTION_ID)) {
            statement.setString(1, transactionId.value());
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? Optional.of(readEntry(result)) : Optional.empty();
            }
        }
    }

    /**
     * Writes the entry, then reads it back in the same transaction so the caller gets the row as
     * stored, with its entry ID. A duplicate transaction ID fails with the database's UNIQUE error.
     */
    @Override
    public LedgerEntry insert(Connection connection, NewLedgerEntry entry) throws SQLException {
        Objects.requireNonNull(entry, "entry");
        try (PreparedStatement statement = connection.prepareStatement(INSERT)) {
            statement.setString(1, entry.transactionId().value());
            statement.setString(2, entry.type().code());
            statement.setString(3, entry.from().map(UUID::toString).orElse(null));
            statement.setString(4, entry.to().map(UUID::toString).orElse(null));
            statement.setLong(5, entry.amount().minor());
            statement.setString(6, entry.reason().code());
            setOptionalLong(statement, 7, entry.fromBalanceAfter());
            setOptionalLong(statement, 8, entry.toBalanceAfter());
            statement.setLong(9, entry.createdAt());
            statement.executeUpdate();
        }
        return findByTransactionId(connection, entry.transactionId())
                .orElseThrow(() -> new SQLException("Ledger entry " + entry.transactionId() + " was not found after insert"));
    }

    /**
     * @throws IllegalArgumentException if {@code limit} is not 1 to {@value #MAX_HISTORY_PAGE}, or
     *     {@code beforeEntryId} is not positive
     */
    @Override
    public List<LedgerEntry> history(Connection connection, UUID owner, long beforeEntryId, int limit)
            throws SQLException {
        Objects.requireNonNull(owner, "owner");
        if (limit < 1 || limit > MAX_HISTORY_PAGE) {
            throw new IllegalArgumentException("History limit must be 1-" + MAX_HISTORY_PAGE + ", got " + limit);
        }
        if (beforeEntryId <= 0) {
            throw new IllegalArgumentException("beforeEntryId must be positive, got " + beforeEntryId);
        }
        List<LedgerEntry> entries = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(HISTORY)) {
            statement.setLong(1, beforeEntryId);
            statement.setString(2, owner.toString());
            statement.setString(3, owner.toString());
            statement.setInt(4, limit);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    entries.add(readEntry(result));
                }
            }
        }
        return entries;
    }

    /**
     * Reads the current row of a query that selects the ledger columns. The type, ID and reason
     * are kept as stored, so entries of types this version does not know can still be read. A row
     * the table constraints should have prevented is reported as an {@link SQLException}.
     */
    static LedgerEntry readEntry(ResultSet result) throws SQLException {
        Object entryId = result.getObject("entry_id");
        try {
            return new LedgerEntry(readLong(result, "entry_id"),
                    TransactionId.stored(result.getString("transaction_id")),
                    new LedgerTypeCode(result.getString("type")),
                    readOptionalUuid(result.getString("from_uuid"), "from_uuid"),
                    readOptionalUuid(result.getString("to_uuid"), "to_uuid"),
                    Money.ofMinor(readLong(result, "amount_minor")),
                    Reason.stored(result.getString("reason")),
                    readOptionalLong(result, "from_balance_after"),
                    readOptionalLong(result, "to_balance_after"),
                    readLong(result, "created_at"));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new SQLException("Corrupt ledger_entries row (entry_id " + entryId + "): " + e.getMessage(), e);
        }
    }

    static UUID readUuid(String stored, String column) {
        UUID id = UUID.fromString(Objects.requireNonNull(stored, column));
        if (!id.toString().equals(stored)) {
            throw new IllegalArgumentException(column + " is not a UUID in canonical form: " + stored);
        }
        return id;
    }

    static long readLong(ResultSet result, String column) throws SQLException {
        Object value = result.getObject(column);
        if (!(value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(column + " is not an integer: " + value);
        }
        return ((Number) value).longValue();
    }

    private static Optional<UUID> readOptionalUuid(String stored, String column) {
        return stored == null ? Optional.empty() : Optional.of(readUuid(stored, column));
    }

    private static OptionalLong readOptionalLong(ResultSet result, String column) throws SQLException {
        return result.getObject(column) == null ? OptionalLong.empty() : OptionalLong.of(readLong(result, column));
    }

    private static void setOptionalLong(PreparedStatement statement, int index, OptionalLong value) throws SQLException {
        if (value.isPresent()) {
            statement.setLong(index, value.getAsLong());
        } else {
            statement.setObject(index, null);
        }
    }
}
