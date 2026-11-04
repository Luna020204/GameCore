package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.database.DatabaseManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LedgerTypeCheckTest {

    @TempDir
    Path tempDir;

    private final List<String> warnings = new ArrayList<>();
    private final Logger logger = capturingLogger();
    private EconomyTestDatabase migrated;
    private DatabaseManager bare;

    @AfterEach
    void close() {
        if (migrated != null) {
            migrated.close();
        }
        if (bare != null) {
            bare.close();
        }
    }

    @Test
    void theMigratedDatabaseMatchesTheCode() throws Exception {
        migrated = EconomyTestDatabase.open(tempDir);

        migrated.submit(c -> {
            LedgerTypeCheck.check(c, logger);
            return null;
        });

        assertEquals(List.of(), warnings);
    }

    @Test
    void typesOnlyTheDatabaseKnowsAreAllowedAndLogged() throws Exception {
        migrated = EconomyTestDatabase.open(tempDir);
        migrated.exec("INSERT INTO ledger_entry_types VALUES ('FEE', 1, 0)");

        migrated.submit(c -> {
            LedgerTypeCheck.check(c, logger);
            return null;
        });

        assertEquals(1, warnings.size());
        assertTrue(warnings.getFirst().contains("FEE"), warnings.getFirst());
    }

    @Test
    void aMissingTypeStopsStartup() throws Exception {
        Throwable failure = checkAgainstTypes("('MINT', 0, 1), ('SINK', 1, 0)");

        assertInstanceOf(IllegalStateException.class, failure);
        assertTrue(failure.getMessage().contains("TRANSFER is missing"), failure.getMessage());
    }

    @Test
    void aTypeWithOtherSidesStopsStartup() throws Exception {
        Throwable failure = checkAgainstTypes("('MINT', 1, 1), ('SINK', 1, 0), ('TRANSFER', 1, 1)");

        assertInstanceOf(IllegalStateException.class, failure);
        assertTrue(failure.getMessage().contains("MINT has has_from=true"), failure.getMessage());
    }

    // The production table cannot be changed, so a mismatch is built in a database of its own.
    private Throwable checkAgainstTypes(String rows) throws Exception {
        bare = new DatabaseManager(tempDir.resolve("bare.db"), EconomyTestDatabase.LOGGER);
        EconomyTestDatabase.await(bare.open());
        EconomyTestDatabase.await(bare.submit(c -> {
            EconomyTestDatabase.run(c, "CREATE TABLE ledger_entry_types (type TEXT PRIMARY KEY, has_from INTEGER, has_to INTEGER)");
            EconomyTestDatabase.run(c, "INSERT INTO ledger_entry_types VALUES " + rows);
            return null;
        }));
        return EconomyTestDatabase.rootFailure(bare.submit(c -> {
            LedgerTypeCheck.check(c, logger);
            return null;
        }));
    }

    private Logger capturingLogger() {
        Logger captured = Logger.getAnonymousLogger();
        captured.setUseParentHandlers(false);
        captured.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                warnings.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return captured;
    }
}
