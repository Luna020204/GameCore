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
    final Path folder;

    private EconomyTestDatabase(DatabaseManager database, Path folder) {
        this.database = database;
        this.folder = folder;
    }

    static EconomyTestDatabase open(Path folder) throws Exception {
        DatabaseManager database = new DatabaseManager(file(folder), LOGGER);
        await(database.open());
        await(new MigrationRunner(Migrations.all(), Clock.systemUTC(), LOGGER).migrate(database));
        return new EconomyTestDatabase(database, folder);
    }

    static Path file(Path folder) {
        return folder.resolve("gamecore.db");
    }

    /** Closes this database and opens the same file again, as a server restart would. */
    EconomyTestDatabase restart() throws Exception {
        close();
        return open(folder);
    }

    /** Wallets whose balance is not what their ledger entries add up to. */
    long walletsOutOfBalance() throws Exception {
        return Long.parseLong(queryStrings("SELECT count(*) FROM wallets w WHERE w.balance_minor <>"
                + " (SELECT coalesce(sum(amount_minor), 0) FROM ledger_entries WHERE to_uuid = w.player_uuid)"
                + " - (SELECT coalesce(sum(amount_minor), 0) FROM ledger_entries WHERE from_uuid = w.player_uuid)").getFirst());
    }

    /** Total balances minus money created (no payer) plus money removed (no receiver); 0 when consistent. */
    long supplyDifference() throws Exception {
        return Long.parseLong(queryStrings("SELECT coalesce((SELECT sum(balance_minor) FROM wallets), 0)"
                + " - (coalesce((SELECT sum(amount_minor) FROM ledger_entries WHERE from_uuid IS NULL), 0)"
                + " - coalesce((SELECT sum(amount_minor) FROM ledger_entries WHERE to_uuid IS NULL), 0))").getFirst());
    }

    void addPlayer(UUID id) throws Exception {
        exec("INSERT INTO players VALUES ('" + id + "', 'p" + id.toString().substring(0, 8) + "', 1, 1)");
    }

    /** The player logs in: their wallet is made the only way production makes one, in a transaction of its own. */
    void login(WalletProvisioning provisioning, UUID... ids) throws Exception {
        for (UUID id : ids) {
            inTransaction(connection -> provisioning.ensureWallet(connection, id, 1));
        }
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
