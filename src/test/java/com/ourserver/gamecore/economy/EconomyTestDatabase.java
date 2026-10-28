package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.database.MigrationRunner;
import com.ourserver.gamecore.database.Migrations;
import com.ourserver.gamecore.database.SqlWork;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertThrows;

/** A real, fully migrated SQLite database in a temporary folder, for economy tests. */
final class EconomyTestDatabase implements AutoCloseable {

    static final long WAIT_SECONDS = 10;
    static final Logger LOGGER = Logger.getLogger(EconomyTestDatabase.class.getName());

    final DatabaseManager database;

    private EconomyTestDatabase(DatabaseManager database) {
        this.database = database;
    }

    static EconomyTestDatabase open(Path folder) throws Exception {
        DatabaseManager database = new DatabaseManager(folder.resolve("gamecore.db"), LOGGER);
        await(database.open());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(database));
        return new EconomyTestDatabase(database);
    }

    void addPlayer(UUID id) throws Exception {
        exec("INSERT INTO players VALUES ('" + id + "', 'p" + id.toString().substring(0, 8) + "', 1, 1)");
    }

    <T> T submit(SqlWork<T> work) throws Exception {
        return await(database.submit(work));
    }

    <T> T inTransaction(SqlWork<T> work) throws Exception {
        return await(database.inTransaction(work));
    }

    void exec(String sql) throws Exception {
        submit(connection -> {
            run(connection, sql);
            return null;
        });
    }

    static void run(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    List<String> queryStrings(String sql) throws Exception {
        return submit(connection -> {
            List<String> values = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql);
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    values.add(result.getString(1));
                }
            }
            return values;
        });
    }

    /** The innermost cause of a failed database future. */
    static Throwable rootFailure(CompletableFuture<?> future) {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> future.get(WAIT_SECONDS, TimeUnit.SECONDS));
        Throwable cause = e;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Override
    public void close() {
        database.close();
    }
}
