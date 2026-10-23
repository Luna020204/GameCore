package com.ourserver.gamecore.database;

/**
 * Thrown when opening the database or running work on it fails.
 * The original {@link java.sql.SQLException} or I/O error is kept as the cause.
 */
public class DatabaseException extends RuntimeException {

    public DatabaseException(String message, Throwable cause) {
        super(message, cause);
    }
}
