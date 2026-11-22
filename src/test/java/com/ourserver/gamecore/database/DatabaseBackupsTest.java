package com.ourserver.gamecore.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GDD 10.1/10.3 database backups on real SQLite files. */
class DatabaseBackupsTest {

    private static final Logger LOGGER = Logger.getLogger(DatabaseBackupsTest.class.getName());
    private static final Migration V1 = Migration.ofStatements(1, "Create alpha", "CREATE TABLE alpha (id INTEGER PRIMARY KEY)");
    private static final Migration V2 = Migration.ofStatements(2, "Create beta", "CREATE TABLE beta (id INTEGER PRIMARY KEY)");

    @TempDir
    Path folder;

    private Path file() {
        return folder.resolve("gamecore.db");
    }

    private DatabaseManager start(List<Migration> migrations) {
        return DatabaseBootstrap.start(new DatabaseSettings(file(), Duration.ofSeconds(10), Duration.ofSeconds(5)),
                LOGGER, migrations, Clock.systemUTC());
    }

    private static Clock at(String instant) {
        return Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
    }

    @Test
    void aBackupIsACheckedCopyOfTheData() throws Exception {
        DatabaseManager database = start(List.of(V1));
        try {
            await(database.submit(connection -> {
                try (PreparedStatement insert = connection.prepareStatement("INSERT INTO alpha VALUES (7)")) {
                    return insert.executeUpdate();
                }
            }));

            DatabaseBackups.BackupResult result =
                    await(new DatabaseBackups(database, 5, at("2026-11-21T10:00:00Z"), LOGGER).backup());

            assertEquals(folder.resolve("backups").resolve("gamecore-20261121-100000.db"), result.file());
            assertEquals(1, result.schemaVersion());
            assertTrue(result.sizeBytes() > 0);
            assertEquals(7, queryInt(result.file(), "SELECT id FROM alpha"));
        } finally {
            database.close(Duration.ofSeconds(5));
        }
    }

    @Test
    void onlyTheNewestScheduledCopiesAreKept() throws Exception {
        DatabaseManager database = start(List.of(V1));
        try {
            for (int hour = 10; hour < 15; hour++) {
                await(new DatabaseBackups(database, 3, at("2026-11-21T" + hour + ":00:00Z"), LOGGER).backup());
            }
            DatabaseBackups backups = new DatabaseBackups(database, 3, Clock.systemUTC(), LOGGER);

            assertEquals(List.of("gamecore-20261121-140000.db", "gamecore-20261121-130000.db",
                    "gamecore-20261121-120000.db"), backups.scheduled().stream().map(p -> p.getFileName().toString()).toList());
        } finally {
            database.close(Duration.ofSeconds(5));
        }
    }

    @Test
    void twoCopiesInTheSameSecondDoNotOverwrite() throws Exception {
        DatabaseManager database = start(List.of(V1));
        try {
            DatabaseBackups backups = new DatabaseBackups(database, 5, at("2026-11-21T10:00:00Z"), LOGGER);
            Path first = await(backups.backup()).file();
            Path second = await(backups.backup()).file();

            assertFalse(first.equals(second));
            assertEquals(2, backups.scheduled().size());
        } finally {
            database.close(Duration.ofSeconds(5));
        }
    }

    @Test
    void migratingAnExistingDatabaseCopiesItFirstAndPruningLeavesThatCopy() throws Exception {
        start(List.of(V1)).close(Duration.ofSeconds(5));
        DatabaseManager database = start(List.of(V1, V2));
        try {
            List<Path> copies = DatabaseBackups.list(folder.resolve("backups"), DatabaseBackups.PRE_MIGRATION_PREFIX);
            assertEquals(1, copies.size());
            assertTrue(copies.getFirst().getFileName().toString().startsWith("premigration-v1-"));
            assertEquals(1, DatabaseBackups.verify(copies.getFirst()).schemaVersion());

            await(new DatabaseBackups(database, 1, at("2026-11-21T10:00:00Z"), LOGGER).backup());
            await(new DatabaseBackups(database, 1, at("2026-11-21T11:00:00Z"), LOGGER).backup());
            assertEquals(copies, DatabaseBackups.list(folder.resolve("backups"), DatabaseBackups.PRE_MIGRATION_PREFIX));
        } finally {
            database.close(Duration.ofSeconds(5));
        }
    }

    @Test
    void aNewOrUpToDateDatabaseIsNotCopiedAtStartup() throws Exception {
        start(List.of(V1)).close(Duration.ofSeconds(5));
        start(List.of(V1)).close(Duration.ofSeconds(5));

        assertFalse(Files.exists(folder.resolve("backups")));
    }

    @Test
    void aDamagedOrMissingCopyFailsTheCheck() throws Exception {
        Path junk = Files.writeString(folder.resolve("junk.db"), "not a database at all, just text ".repeat(200));

        assertThrows(SQLException.class, () -> DatabaseBackups.verify(junk));
        assertThrows(SQLException.class, () -> DatabaseBackups.verify(folder.resolve("missing.db")));
    }

    @Test
    void settingsHaveSafeDefaultsAndRanges() {
        assertEquals(new BackupSettings(60, 24), BackupSettings.parse(null, null));
        assertFalse(BackupSettings.parse(0, 5).scheduled());
        assertThrows(IllegalArgumentException.class, () -> BackupSettings.parse(-1, 5));
        assertThrows(IllegalArgumentException.class, () -> BackupSettings.parse(1441, 5));
        assertThrows(IllegalArgumentException.class, () -> BackupSettings.parse(60, 0));
        assertThrows(IllegalArgumentException.class, () -> BackupSettings.parse("60", 5));
        assertThrows(IllegalArgumentException.class, () -> BackupSettings.parse(1.5, 5));
    }

    private static int queryInt(Path file, String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = statement.executeQuery()) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }
}
