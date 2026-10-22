package com.ourserver.gamecore.database;

import java.sql.PreparedStatement;
import java.util.List;
import java.util.Objects;

/**
 * One schema change, identified by a version number starting at 1.
 *
 * <p>Once a migration has been released, never edit it: add a new one instead. The runner
 * refuses to start if the description stored in the database no longer matches the code.
 *
 * @param version     1 for the first migration, then one higher for each next one
 * @param description short text stored with the version, for example "Create players table"
 * @param apply       the change itself; it runs inside the runner's transaction
 */
public record Migration(int version, String description, SqlWork<Void> apply) {

    public Migration {
        if (version < 1) {
            throw new IllegalArgumentException("Migration versions start at 1, got " + version);
        }
        Objects.requireNonNull(description, "description");
        if (description.isBlank()) {
            throw new IllegalArgumentException("Migration V" + version + " needs a description");
        }
        Objects.requireNonNull(apply, "apply");
    }

    /**
     * A migration made of fixed SQL statements, run in order with {@link PreparedStatement}.
     * Write the statements as constants in code; never build them from input.
     *
     * <p>Each string must hold exactly one statement, and is checked here, when the migration is
     * created, by the same rules that guard all database work (see {@link SqlGuard}): no second
     * statement, no transaction control, no ATTACH/DETACH or VACUUM, no load_extension(), and
     * only read-only PRAGMAs.
     *
     * @throws IllegalArgumentException if there are no statements or one of them is refused
     */
    public static Migration ofStatements(int version, String description, String... statements) {
        List<String> sql = List.of(statements);
        if (sql.isEmpty()) {
            throw new IllegalArgumentException("Migration V" + version + " has no statements");
        }
        for (int i = 0; i < sql.size(); i++) {
            try {
                SqlGuard.check(sql.get(i));
            } catch (IllegalStateException e) {
                throw new IllegalArgumentException("Migration V" + version + ", statement " + (i + 1) + ": "
                        + e.getMessage(), e);
            }
        }
        return new Migration(version, description, connection -> {
            for (String statementSql : sql) {
                try (PreparedStatement statement = connection.prepareStatement(statementSql)) {
                    statement.execute();
                }
            }
            return null;
        });
    }
}
