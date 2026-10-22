package com.ourserver.gamecore.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/**
 * Brings the database schema up to the latest {@link Migration}, recording each applied
 * version in the {@value #VERSION_TABLE} table.
 *
 * <p>The whole run, from checking the database to applying the last migration, is one piece
 * of work on the database thread, so no other GameCore database work can run in between.
 * Each migration and its version row are written in one transaction: either both are saved
 * or neither is.
 *
 * <p>The runner refuses to start, and changes nothing, when:
 * <ul>
 *   <li>the migration list has a duplicate, a gap, or does not start at version 1;</li>
 *   <li>the database has tables but no version history, so its real version is unknown;</li>
 *   <li>{@value #VERSION_TABLE} does not have the expected columns and constraints;</li>
 *   <li>the recorded versions have a gap, or go past the newest migration in code (a downgrade);</li>
 *   <li>a recorded description differs from the migration in code.</li>
 * </ul>
 */
public final class MigrationRunner {

    static final String VERSION_TABLE = "schema_version";

    private static final String CREATE_VERSION_TABLE = """
            CREATE TABLE schema_version (
                version     INTEGER NOT NULL PRIMARY KEY,
                description TEXT    NOT NULL,
                applied_at  INTEGER NOT NULL
            )""";
    private static final String LIST_USER_TABLES =
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite\\_%' ESCAPE '\\'"
                    + " ORDER BY name";
    private static final String VERSION_TABLE_COLUMNS = "PRAGMA table_info(schema_version)";
    private static final String SELECT_VERSIONS = "SELECT version, description FROM schema_version ORDER BY version";
    private static final String SELECT_CURRENT_VERSION = "SELECT COALESCE(MAX(version), 0) FROM schema_version";
    private static final String INSERT_VERSION =
            "INSERT INTO schema_version (version, description, applied_at) VALUES (?, ?, ?)";

    // name, declared type, NOT NULL, primary key position (0 = not part of the key)
    private static final List<ExpectedColumn> EXPECTED_COLUMNS = List.of(
            new ExpectedColumn("version", "INTEGER", true, 1),
            new ExpectedColumn("description", "TEXT", true, 0),
            new ExpectedColumn("applied_at", "INTEGER", true, 0));

    private final List<Migration> migrations;
    private final Clock clock;
    private final Logger logger;

    public MigrationRunner(List<Migration> migrations, Clock clock, Logger logger) {
        this.migrations = List.copyOf(migrations);
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /**
     * Checks the database and applies every pending migration on the database thread.
     *
     * <p>The future fails, and no success result is returned, if anything is wrong. A failing
     * migration is rolled back together with its version row; migrations applied before it in
     * the same run stay applied, and the next run continues from there.
     */
    public CompletableFuture<MigrationResult> migrate(DatabaseManager database) {
        Objects.requireNonNull(database, "database");
        try {
            validateMigrationList();
        } catch (MigrationException e) {
            return CompletableFuture.failedFuture(e);
        }
        // The runner controls transactions itself, so it gets the real connection. Each
        // migration body only ever sees a guarded one (see apply()).
        return database.submitInternal(this::run);
    }

    private void validateMigrationList() {
        for (int i = 0; i < migrations.size(); i++) {
            int expected = i + 1;
            int actual = migrations.get(i).version();
            if (actual != expected) {
                throw new MigrationException("Migration list is invalid: position " + expected + " has V" + actual
                        + ", but versions must start at 1 and go up by one with no duplicates or gaps");
            }
        }
    }

    private MigrationResult run(Connection connection) throws SQLException {
        List<String> userTables = listUserTables(connection);
        if (!userTables.contains(VERSION_TABLE)) {
            if (!userTables.isEmpty()) {
                throw new MigrationException("Database has tables " + userTables + " but no " + VERSION_TABLE
                        + " table, so its schema version is unknown. Refusing to migrate it.");
            }
            DatabaseManager.runInTransaction(connection, c -> {
                execute(c, CREATE_VERSION_TABLE);
                return null;
            });
            logger.info("Created " + VERSION_TABLE + " table in a new database");
        } else {
            checkVersionTableStructure(connection);
        }

        List<RecordedVersion> recorded = readRecordedVersions(connection);
        if (recorded.isEmpty() && userTables.size() > 1) {
            List<String> others = new ArrayList<>(userTables);
            others.remove(VERSION_TABLE);
            throw new MigrationException("Database has tables " + others + " but no recorded schema version."
                    + " Refusing to treat it as version 0.");
        }
        checkRecordedVersions(recorded);

        int previousVersion = recorded.size();
        List<Integer> applied = new ArrayList<>();
        for (Migration migration : migrations.subList(previousVersion, migrations.size())) {
            apply(connection, migration);
            applied.add(migration.version());
        }

        int currentVersion = migrations.size();
        if (applied.isEmpty()) {
            logger.info("Database schema is up to date at version " + currentVersion);
        } else {
            logger.info("Database schema migrated from version " + previousVersion + " to " + currentVersion);
        }
        return new MigrationResult(previousVersion, currentVersion, applied);
    }

    private void apply(Connection connection, Migration migration) {
        try {
            DatabaseManager.runInTransaction(connection, c -> {
                // Re-checked inside the transaction, which holds the write lock.
                int current = queryInt(c, SELECT_CURRENT_VERSION);
                if (current != migration.version() - 1) {
                    throw new MigrationException("Schema version changed to " + current
                            + " while migrating; expected " + (migration.version() - 1));
                }
                // The body cannot commit, roll back or begin anything: it would split this transaction.
                DatabaseManager.runGuarded(c, migration.apply());
                try (PreparedStatement insert = c.prepareStatement(INSERT_VERSION)) {
                    insert.setInt(1, migration.version());
                    insert.setString(2, migration.description());
                    insert.setLong(3, clock.millis());
                    insert.executeUpdate();
                }
                return null;
            });
        } catch (SQLException | RuntimeException e) {
            throw new MigrationException("Migration V" + migration.version() + " (" + migration.description()
                    + ") failed and was rolled back, together with its version record", e);
        }
        logger.info("Applied migration V" + migration.version() + ": " + migration.description());
    }

    private static void checkVersionTableStructure(Connection connection) throws SQLException {
        List<ExpectedColumn> actual = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(VERSION_TABLE_COLUMNS);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                actual.add(new ExpectedColumn(
                        result.getString("name"),
                        result.getString("type").toUpperCase(Locale.ROOT),
                        result.getInt("notnull") == 1,
                        result.getInt("pk")));
            }
        }
        if (!actual.equals(EXPECTED_COLUMNS)) {
            throw new MigrationException("The " + VERSION_TABLE + " table has an unexpected structure. Expected "
                    + EXPECTED_COLUMNS + " but found " + actual + ". Refusing to migrate.");
        }
    }

    private void checkRecordedVersions(List<RecordedVersion> recorded) {
        for (int i = 0; i < recorded.size(); i++) {
            RecordedVersion row = recorded.get(i);
            if (row.version() != i + 1) {
                throw new MigrationException("Recorded schema versions are not 1.." + recorded.size()
                        + " without gaps: found V" + row.version() + " at position " + (i + 1));
            }
        }
        if (recorded.size() > migrations.size()) {
            throw new MigrationException("Database is at schema version " + recorded.size()
                    + ", newer than this plugin's latest migration V" + migrations.size()
                    + ". Refusing to downgrade; use a newer plugin build.");
        }
        for (RecordedVersion row : recorded) {
            Migration migration = migrations.get(row.version() - 1);
            if (!migration.description().equals(row.description())) {
                throw new MigrationException("Migration V" + row.version() + " was applied as \""
                        + row.description() + "\" but the code now says \"" + migration.description()
                        + "\". Released migrations must not change.");
            }
        }
    }

    private static List<String> listUserTables(Connection connection) throws SQLException {
        List<String> tables = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(LIST_USER_TABLES);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                tables.add(result.getString(1));
            }
        }
        return tables;
    }

    private static List<RecordedVersion> readRecordedVersions(Connection connection) throws SQLException {
        List<RecordedVersion> versions = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(SELECT_VERSIONS);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                versions.add(new RecordedVersion(result.getInt(1), result.getString(2)));
            }
        }
        return versions;
    }

    private static int queryInt(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getInt(1);
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    private record ExpectedColumn(String name, String type, boolean notNull, int primaryKeyPosition) {
    }

    private record RecordedVersion(int version, String description) {
    }
}
