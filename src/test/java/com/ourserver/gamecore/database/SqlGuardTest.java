package com.ourserver.gamecore.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SqlGuardTest {

    private static void assertRefused(String sql) {
        assertThrows(IllegalStateException.class, () -> SqlGuard.check(sql), sql);
    }

    private static void assertAllowed(String sql) {
        assertDoesNotThrow(() -> SqlGuard.check(sql), sql);
    }

    // --- review finding M3: one statement per prepare ---

    @ParameterizedTest
    @ValueSource(strings = {
            "CREATE TABLE a (id INTEGER); CREATE TABLE b (id INTEGER)",
            "SELECT 1; SELECT 2",
            "SELECT 1;;",
            "SELECT 1; -- comment\n SELECT 2",
            "INSERT INTO t VALUES ('a'); DROP TABLE t",
            "SELECT 1; COMMIT",
            "SELECT 'a;b'; SELECT 2"
    })
    void moreThanOneStatementIsRefused(String sql) {
        assertRefused(sql);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT 1",
            "SELECT 1;",
            "SELECT 1 ;   ",
            "SELECT 1; -- trailing comment",
            "SELECT 1; /* trailing comment */",
            "CREATE TABLE notes (id INTEGER PRIMARY KEY, text TEXT NOT NULL);"
    })
    void oneStatementWithOptionalTrailingSemicolonIsAllowed(String sql) {
        assertAllowed(sql);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT 'a;b'",
            "SELECT 'it''s; fine'",
            "SELECT \"col;name\" FROM t",
            "SELECT \"say \"\"hi\"\";\" FROM t",
            "SELECT [a;b] FROM t",
            "SELECT `a;b` FROM t",
            "SELECT 1 /* ; */",
            "SELECT 1 -- ;\n",
            "SELECT x'3B'"
    })
    void semicolonsInsideStringsNamesAndCommentsAreNotStatementBreaks(String sql) {
        assertAllowed(sql);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT 'unterminated",
            "SELECT \"unterminated",
            "SELECT `unterminated",
            "SELECT [unterminated",
            "SELECT 1 /* never closed",
            "",
            "   ",
            "-- only a comment",
            "/* only a comment */"
    })
    void unterminatedOrEmptyTextIsRefused(String sql) {
        assertRefused(sql);
    }

    // --- CREATE TRIGGER: semicolons belong to the body ---

    @ParameterizedTest
    @ValueSource(strings = {
            "CREATE TRIGGER copy AFTER INSERT ON a BEGIN INSERT INTO b VALUES (NEW.id); UPDATE c SET n = n + 1; END",
            "CREATE TRIGGER copy AFTER INSERT ON a BEGIN INSERT INTO b VALUES (NEW.id); END;",
            "CREATE TEMP TRIGGER t AFTER INSERT ON a BEGIN SELECT 1; END",
            "create temporary trigger t after insert on a begin select 1; end",
            "CREATE TRIGGER t AFTER INSERT ON a BEGIN UPDATE b SET x = CASE WHEN NEW.id > 1 THEN 1 ELSE 0 END; END",
            "CREATE TRIGGER t AFTER INSERT ON a BEGIN SELECT 'END;'; END"
    })
    void triggerWithItsBodyIsOneStatement(String sql) {
        assertAllowed(sql);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "CREATE TRIGGER t AFTER INSERT ON a BEGIN SELECT 1; END; DROP TABLE a",
            "CREATE TRIGGER t AFTER INSERT ON a BEGIN SELECT 1; END; SELECT CASE WHEN 1 THEN 2 END",
            "CREATE TRIGGER t AFTER INSERT ON a; BEGIN SELECT 1; END",
            "CREATE TRIGGER t AFTER INSERT ON a WHEN 1 SELECT 1",
            "CREATE TRIGGER t AFTER INSERT ON a BEGIN SELECT 1;",
            "CREATE TRIGGER t AFTER INSERT ON a BEGIN BEGIN; SELECT 1; END",
            "CREATE TRIGGER t AFTER INSERT ON a BEGIN SELECT 1; END;;"
    })
    void triggerWithExtraOrUnclearStructureIsRefused(String sql) {
        assertRefused(sql);
    }

    // --- transaction control (M4) ---

    @ParameterizedTest
    @ValueSource(strings = {
            "BEGIN", "begin immediate", "  COMMIT", "Commit Transaction", "END", "ROLLBACK", "rollback to s",
            "SAVEPOINT s", "RELEASE s", "/* leading comment */ ROLLBACK", "-- line comment\nCOMMIT",
            "\n\t /* a */ -- b\n BEGIN DEFERRED"
    })
    void transactionControlIsRefused(String sql) {
        assertRefused(sql);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "CREATE TABLE begin_log (id INTEGER)",
            "SELECT 'COMMIT'",
            "INSERT INTO notes (text) VALUES ('ROLLBACK')",
            "/* COMMIT */ SELECT 1",
            "-- BEGIN\nSELECT 1",
            "SELECT \"end\" FROM t",
            "WITH x AS (SELECT 1) SELECT * FROM x"
    })
    void keywordsInsideOtherStatementsAreFine(String sql) {
        assertAllowed(sql);
    }

    // --- ATTACH / DETACH ---

    @ParameterizedTest
    @ValueSource(strings = {
            "ATTACH DATABASE 'other.db' AS other",
            "attach 'other.db' as other",
            "DETACH DATABASE other",
            "/* c */ DETACH other"
    })
    void attachAndDetachAreRefused(String sql) {
        assertRefused(sql);
    }

    // --- VACUUM and load_extension() ---

    @ParameterizedTest
    @ValueSource(strings = {
            "VACUUM",
            "vacuum INTO 'C:/elsewhere/copy.db'",
            "VACUUM main INTO '/tmp/copy.db'",
            "/* c */ VACUUM"
    })
    void vacuumIsRefused(String sql) {
        assertRefused(sql);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT load_extension('x')",
            "SELECT LOAD_EXTENSION ('x')",
            "SELECT \"load_extension\"('x')",
            "SELECT [load_extension]('x')",
            "SELECT `load_extension`('x')",
            "SELECT load_extension /* c */ ('x')",
            "SELECT 1 WHERE load_extension('x', 'entry') IS NULL",
            "INSERT INTO t VALUES (load_extension('x'))"
    })
    void loadExtensionCallsAreRefused(String sql) {
        assertRefused(sql);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT 'load_extension(x)'",
            "SELECT 1 -- load_extension('x')",
            "SELECT 1 /* load_extension('x') */",
            "SELECT load_extension_count FROM t",
            "SELECT \"load_extension\" FROM t",
            "CREATE TABLE vacuum_log (id INTEGER)"
    })
    void lookalikesInStringsCommentsAndNamesAreAllowed(String sql) {
        assertAllowed(sql);
    }

    // --- PRAGMA allowlist ---

    @ParameterizedTest
    @ValueSource(strings = {
            "PRAGMA foreign_keys",
            "pragma journal_mode;",
            "PRAGMA user_version",
            "PRAGMA integrity_check",
            "PRAGMA table_info(notes)",
            "PRAGMA table_info('notes')",
            "PRAGMA index_list(\"notes\")",
            "PRAGMA foreign_key_check(notes)",
            "PRAGMA integrity_check(10)"
    })
    void readOnlyPragmasAreAllowed(String sql) {
        assertAllowed(sql);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "PRAGMA foreign_keys = OFF",
            "PRAGMA foreign_keys(OFF)",
            "PRAGMA journal_mode = DELETE",
            "PRAGMA journal_mode(DELETE)",
            "PRAGMA user_version = 5",
            "PRAGMA user_version(5)",
            "PRAGMA busy_timeout(0)",
            "PRAGMA synchronous = OFF",
            "PRAGMA locking_mode = EXCLUSIVE",
            "PRAGMA locking_mode",
            "PRAGMA writable_schema = ON",
            "PRAGMA query_only = 1",
            "PRAGMA cache_size = 1",
            "PRAGMA main.table_info(notes)",
            "PRAGMA table_info",
            "PRAGMA table_info(notes) extra",
            "PRAGMA table_info(notes, other)",
            "PRAGMA \"foreign_keys\"",
            "PRAGMA"
    })
    void pragmasThatChangeStateOrAreNotListedAreRefused(String sql) {
        assertRefused(sql);
    }

    @Test
    void tokenizerKeepsQuotedTextTogether() {
        List<SqlGuard.Token> tokens = SqlGuard.tokenize("SELECT 'a;b', \"c\"\"d\" -- x\n;");

        assertEquals(List.of(
                new SqlGuard.Token(SqlGuard.Kind.WORD, "SELECT"),
                new SqlGuard.Token(SqlGuard.Kind.STRING, "'a;b'"),
                new SqlGuard.Token(SqlGuard.Kind.SYMBOL, ","),
                new SqlGuard.Token(SqlGuard.Kind.QUOTED_NAME, "\"c\"\"d\""),
                new SqlGuard.Token(SqlGuard.Kind.SEMICOLON, ";")), tokens);
    }
}
