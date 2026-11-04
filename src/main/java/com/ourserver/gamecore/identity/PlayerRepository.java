package com.ourserver.gamecore.identity;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * Stores player accounts. Methods run on the connection they are given and never commit, roll
 * back or start work of their own; the caller decides the thread and the transaction.
 */
public interface PlayerRepository {

    /**
     * The account stored under this exact UUID.
     *
     * <p>The lookup matches the UUID's canonical text only. A row whose stored UUID text is not
     * canonical (for example upper case) never matches, so it is not returned and not reported here.
     *
     * @return the account, or empty if no row matches
     * @throws SQLException if the matching row has a field the table constraints should have prevented
     */
    Optional<PlayerAccount> find(Connection connection, UUID id) throws SQLException;

    /**
     * Stores {@code account} unless an account with the same UUID already exists.
     *
     * @return true if the account was stored, false if the UUID was already there (nothing changed)
     */
    boolean insertIfAbsent(Connection connection, PlayerAccount account) throws SQLException;

    /**
     * Records a login of an existing account: sets the name and moves {@code lastSeenAt} forward to
     * {@code seenAt}. {@code firstSeenAt} never changes. If {@code seenAt} is older than the stored
     * {@code lastSeenAt} (for example after the clock moved back), neither field changes.
     *
     * @return true if the account exists, false if there is no account with this UUID
     */
    boolean recordSeen(Connection connection, UUID id, String name, long seenAt) throws SQLException;
}
