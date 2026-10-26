package com.ourserver.gamecore.database;

import java.sql.SQLException;

/**
 * COMMIT failed in a way that leaves it unknown whether the work was committed. The database
 * manager becomes FAILED when this happens. Callers must not assume either outcome: work that
 * must not happen twice (such as a payment) needs its own check, for example a unique
 * transaction ID that can be looked up after a restart.
 */
public final class CommitOutcomeUnknownException extends SQLException {

    CommitOutcomeUnknownException(String message, SQLException commitFailure) {
        super(message, commitFailure);
    }
}
