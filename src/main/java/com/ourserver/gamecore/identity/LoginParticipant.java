package com.ourserver.gamecore.identity;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Work another module does as part of recording a login, in the same database transaction, so
 * either the account and that work are both stored or neither is. Identity does not know which
 * modules take part; they are handed in when the services are built.
 *
 * <p>This is an internal extension contract between GameCore's own modules, not an API for other
 * plugins; it is public only because the modules live in different packages.
 *
 * <p>{@link PlayerAccountService} calls its participants after writing and reading back the account,
 * in the order of the list it was built with. The connection belongs to the login transaction, and
 * the service that owns it alone opens, commits and rolls back that transaction. A participant runs
 * on the database thread inside it and only uses the connection: it never begins, commits or rolls
 * back a transaction, never keeps the connection after returning, never calls
 * {@code DatabaseManager.submit} or {@code inTransaction}, and never waits. Throwing rolls the whole
 * login record back, including what earlier participants wrote; later participants are not called,
 * and the login fails.
 */
@FunctionalInterface
public interface LoginParticipant {

    /**
     * @param connection the login transaction's connection
     * @param account    the account as stored by this login
     * @param newAccount true if this login created the account
     */
    void onLogin(Connection connection, PlayerAccount account, boolean newAccount) throws SQLException;
}
