package com.ourserver.gamecore.database;

import java.util.List;

/**
 * What a successful migration run did.
 *
 * @param previousVersion schema version before the run, 0 for a new database
 * @param currentVersion  schema version after the run
 * @param appliedVersions versions applied by this run, in order; empty if it was up to date
 */
public record MigrationResult(int previousVersion, int currentVersion, List<Integer> appliedVersions) {

    public MigrationResult {
        appliedVersions = List.copyOf(appliedVersions);
    }
}
