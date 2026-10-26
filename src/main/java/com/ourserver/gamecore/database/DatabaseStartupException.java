package com.ourserver.gamecore.database;

/**
 * Thrown when the database could not be opened and migrated within the startup deadline.
 * The cause says what went wrong. By the time this is thrown the database has been closed.
 */
public class DatabaseStartupException extends DatabaseException {

    public DatabaseStartupException(String message, Throwable cause) {
        super(message, cause);
    }
}
