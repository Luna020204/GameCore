package com.ourserver.gamecore.database;

/**
 * Thrown when the schema cannot be brought up to date safely: the migration list is invalid,
 * the database is in a state the runner does not recognise, or a migration failed.
 */
public class MigrationException extends DatabaseException {

    public MigrationException(String message) {
        super(message, null);
    }

    public MigrationException(String message, Throwable cause) {
        super(message, cause);
    }
}
