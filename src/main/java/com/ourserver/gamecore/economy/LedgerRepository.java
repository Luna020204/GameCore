package com.ourserver.gamecore.economy;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Storage for the append-only ledger. Each method runs on the caller's connection, inside the
 * caller's transaction, and opens none itself. Package-private: {@link #insert} is the only way an
 * entry is written, and it takes a {@link NewLedgerEntry}, so only supported types can be written.
 */
interface LedgerRepository {

    Optional<LedgerEntry> findByTransactionId(Connection connection, TransactionId transactionId) throws SQLException;

    /** Writes the entry and returns it as stored, with its entry ID. */
    LedgerEntry insert(Connection connection, NewLedgerEntry entry) throws SQLException;

    /**
     * Entries where {@code owner} pays or receives, newest first, with an entry ID below
     * {@code beforeEntryId} ({@link Long#MAX_VALUE} for the first page).
     *
     * @param limit 1 to 100
     */
    List<LedgerEntry> history(Connection connection, UUID owner, long beforeEntryId, int limit) throws SQLException;
}
