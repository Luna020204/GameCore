package com.ourserver.gamecore.database;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Checks SQL text before database work prepares it.
 *
 * <p><b>This is not a SQL parser.</b> It splits the text into tokens (words, quoted strings and
 * identifiers, comments, semicolons) and applies a few structural rules. Anything it cannot
 * classify with confidence is refused, so a mistake here rejects valid SQL rather than letting
 * unsafe SQL through. Validity of the SQL itself is left to SQLite.
 *
 * <p>Rules, each failing with {@link IllegalStateException}:
 * <ol>
 *   <li><b>One statement.</b> A semicolon outside strings, quoted identifiers and comments may
 *       only end the text. The one exception is {@code CREATE [TEMP|TEMPORARY] TRIGGER}, whose
 *       {@code BEGIN ... END} body holds its own statements (see {@link #checkTrigger}).</li>
 *   <li><b>No transaction control:</b> BEGIN, COMMIT, END, ROLLBACK, SAVEPOINT, RELEASE.</li>
 *   <li><b>No ATTACH or DETACH, and no VACUUM</b> ({@code VACUUM INTO} writes a file anywhere).</li>
 *   <li><b>No {@code load_extension()}</b>, found as a function name token, bare or quoted,
 *       followed by "(". Text inside strings and comments is never treated as a call.</li>
 *   <li><b>PRAGMA only from an allowlist of read-only forms</b> (see {@link #checkPragma}).</li>
 *   <li>No empty text, and no unterminated string, quoted identifier or block comment.</li>
 * </ol>
 *
 * <p>These rules apply to SQL from database work and migration bodies. The manager's own
 * set-up code, such as the connection PRAGMAs, does not go through them.
 */
final class SqlGuard {

    private static final Set<String> TRANSACTION_CONTROL =
            Set.of("BEGIN", "COMMIT", "END", "ROLLBACK", "SAVEPOINT", "RELEASE");
    private static final Set<String> CONNECTION_CONTROL = Set.of("ATTACH", "DETACH");
    // VACUUM INTO can write a copy of the database to any path. Maintenance belongs in a future admin API.
    private static final Set<String> MAINTENANCE = Set.of("VACUUM");
    // SQL functions that are never allowed, matched on name tokens only, never inside strings or comments.
    private static final Set<String> FORBIDDEN_FUNCTIONS = Set.of("load_extension");

    // Read-only PRAGMAs allowed only in the bare form "PRAGMA name". With a value, in either the
    // "= value" or "(value)" form, several of these change settings, so no argument is accepted.
    static final Set<String> READ_ONLY_PRAGMAS = Set.of(
            "application_id", "busy_timeout", "collation_list", "compile_options", "data_version",
            "database_list", "encoding", "foreign_key_check", "foreign_keys", "freelist_count",
            "integrity_check", "journal_mode", "page_count", "page_size", "quick_check",
            "synchronous", "table_list", "user_version");

    // PRAGMAs whose single argument only names what to inspect, so "PRAGMA name(arg)" stays
    // read-only. The argument must be one name, string or number.
    static final Set<String> INSPECTING_PRAGMAS = Set.of(
            "foreign_key_check", "foreign_key_list", "index_info", "index_list", "index_xinfo",
            "integrity_check", "quick_check", "table_info", "table_xinfo");

    private SqlGuard() {
    }

    /** Checks SQL that database work wants to prepare. */
    static void check(String sql) {
        List<Token> tokens = tokenize(sql);
        if (tokens.isEmpty()) {
            throw refused("The SQL text is empty or only comments");
        }
        String first = tokens.getFirst().keyword();
        if (TRANSACTION_CONTROL.contains(first)) {
            throw refused("Database work must not run " + first
                    + " statements. Use DatabaseManager.inTransaction() for a transaction.");
        }
        if (CONNECTION_CONTROL.contains(first)) {
            throw refused(first + " is not allowed: it changes which databases the shared connection can see");
        }
        if (MAINTENANCE.contains(first)) {
            throw refused(first + " is not allowed in database work. Database maintenance needs a separate admin API.");
        }
        checkFunctions(tokens);
        List<Token> statement = isCreateTrigger(tokens) ? checkTrigger(tokens) : checkSingleStatement(tokens);
        if (first.equals("PRAGMA")) {
            checkPragma(statement);
        }
    }

    // Returns the tokens of the statement without a trailing semicolon.
    private static List<Token> checkSingleStatement(List<Token> tokens) {
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).kind() == Kind.SEMICOLON && i != tokens.size() - 1) {
                throw refused("Only one SQL statement may be prepared at a time; SQLite would silently skip the rest."
                        + " Split it into separate statements.");
            }
        }
        return withoutTrailingSemicolon(tokens);
    }

    /**
     * {@code CREATE TRIGGER ... BEGIN stmt; stmt; END}: semicolons are allowed only inside the
     * body. The body ends at the first END that does not close a CASE expression, and nothing but
     * one semicolon may follow it. A BEGIN inside the body, or a body that never ends, is refused.
     */
    private static List<Token> checkTrigger(List<Token> tokens) {
        int begin = -1;
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).kind() == Kind.SEMICOLON) {
                throw refused("CREATE TRIGGER has a semicolon before its BEGIN ... END body");
            }
            if (tokens.get(i).keyword().equals("BEGIN")) {
                begin = i;
                break;
            }
        }
        if (begin < 0) {
            throw refused("CREATE TRIGGER without a BEGIN ... END body is not supported");
        }
        int caseDepth = 0;
        int end = -1;
        for (int i = begin + 1; i < tokens.size(); i++) {
            String keyword = tokens.get(i).keyword();
            if (keyword.equals("BEGIN")) {
                throw refused("A BEGIN inside a trigger body is not supported");
            } else if (keyword.equals("CASE")) {
                caseDepth++;
            } else if (keyword.equals("END")) {
                if (caseDepth == 0) {
                    end = i;
                    break;
                }
                caseDepth--;
            }
        }
        if (end < 0) {
            throw refused("CREATE TRIGGER body has no closing END");
        }
        int remaining = tokens.size() - end - 1;
        if (remaining > 1 || (remaining == 1 && tokens.getLast().kind() != Kind.SEMICOLON)) {
            throw refused("Only one SQL statement may be prepared at a time: there is more SQL after the trigger's END");
        }
        return withoutTrailingSemicolon(tokens);
    }

    /**
     * Allowed forms only: {@code PRAGMA name} for a name in {@link #READ_ONLY_PRAGMAS}, and
     * {@code PRAGMA name(arg)} for a name in {@link #INSPECTING_PRAGMAS} with one plain argument.
     * Anything else is refused, including every {@code PRAGMA name = value}, every
     * {@code name(value)} form of the read-only list, and schema-qualified names such as
     * {@code main.table_info}.
     */
    private static void checkPragma(List<Token> statement) {
        if (statement.size() >= 2 && statement.get(1).kind() == Kind.WORD) {
            String name = statement.get(1).text().toLowerCase(Locale.ROOT);
            if (statement.size() == 2 && READ_ONLY_PRAGMAS.contains(name)) {
                return;
            }
            if (statement.size() == 5 && INSPECTING_PRAGMAS.contains(name)
                    && statement.get(2).is("(") && statement.get(3).isPlainValue() && statement.get(4).is(")")) {
                return;
            }
        }
        throw refused("This PRAGMA is not allowed in database work. Only read-only forms are: PRAGMA name for "
                + READ_ONLY_PRAGMAS + ", and PRAGMA name(table or index) for " + INSPECTING_PRAGMAS
                + ". Settings are managed by DatabaseManager.");
    }

    // A forbidden function is a name token, bare or quoted, directly followed by "(".
    private static void checkFunctions(List<Token> tokens) {
        for (int i = 0; i + 1 < tokens.size(); i++) {
            Token token = tokens.get(i);
            if ((token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_NAME) && tokens.get(i + 1).is("(")
                    && FORBIDDEN_FUNCTIONS.contains(token.name())) {
                throw refused(token.name() + "() is not allowed in database work");
            }
        }
    }

    private static boolean isCreateTrigger(List<Token> tokens) {
        if (tokens.size() < 2 || !tokens.get(0).keyword().equals("CREATE")) {
            return false;
        }
        String second = tokens.get(1).keyword();
        if (second.equals("TEMP") || second.equals("TEMPORARY")) {
            return tokens.size() > 2 && tokens.get(2).keyword().equals("TRIGGER");
        }
        return second.equals("TRIGGER");
    }

    private static List<Token> withoutTrailingSemicolon(List<Token> tokens) {
        if (tokens.getLast().kind() == Kind.SEMICOLON) {
            return tokens.subList(0, tokens.size() - 1);
        }
        return tokens;
    }

    // --- tokenizer ---

    enum Kind { WORD, STRING, QUOTED_NAME, NUMBER, SEMICOLON, SYMBOL }

    record Token(Kind kind, String text) {

        // The upper-case word for WORD tokens; "" for everything else, so quoted names never match keywords.
        String keyword() {
            return kind == Kind.WORD ? text.toUpperCase(Locale.ROOT) : "";
        }

        // A WORD or quoted name as SQLite resolves it: quotes removed, doubled quotes undone, lower case.
        String name() {
            String raw = text;
            if (kind == Kind.QUOTED_NAME && raw.length() >= 2) {
                char open = raw.charAt(0);
                String inner = raw.substring(1, raw.length() - 1);
                raw = open == '[' ? inner : inner.replace(String.valueOf(open) + open, String.valueOf(open));
            }
            return raw.toLowerCase(Locale.ROOT);
        }

        boolean is(String symbol) {
            return kind == Kind.SYMBOL && text.equals(symbol);
        }

        boolean isPlainValue() {
            return kind == Kind.WORD || kind == Kind.STRING || kind == Kind.QUOTED_NAME || kind == Kind.NUMBER;
        }
    }

    static List<Token> tokenize(String sql) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        int length = sql.length();
        while (i < length) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (sql.startsWith("--", i)) {
                int end = sql.indexOf('\n', i);
                i = end < 0 ? length : end + 1;
            } else if (sql.startsWith("/*", i)) {
                int end = sql.indexOf("*/", i + 2);
                if (end < 0) {
                    throw refused("Unterminated /* comment");
                }
                i = end + 2;
            } else if (c == '\'') {
                i = quoted(sql, i, '\'', Kind.STRING, tokens);
            } else if (c == '"' || c == '`') {
                i = quoted(sql, i, c, Kind.QUOTED_NAME, tokens);
            } else if (c == '[') {
                int end = sql.indexOf(']', i + 1);
                if (end < 0) {
                    throw refused("Unterminated [identifier]");
                }
                tokens.add(new Token(Kind.QUOTED_NAME, sql.substring(i, end + 1)));
                i = end + 1;
            } else if (Character.isLetter(c) || c == '_') {
                int start = i;
                while (i < length && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_'
                        || sql.charAt(i) == '$')) {
                    i++;
                }
                tokens.add(new Token(Kind.WORD, sql.substring(start, i)));
            } else if (Character.isDigit(c)) {
                int start = i;
                while (i < length && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '.')) {
                    i++;
                }
                tokens.add(new Token(Kind.NUMBER, sql.substring(start, i)));
            } else if (c == ';') {
                tokens.add(new Token(Kind.SEMICOLON, ";"));
                i++;
            } else {
                tokens.add(new Token(Kind.SYMBOL, String.valueOf(c)));
                i++;
            }
        }
        return tokens;
    }

    // A quote doubled inside the text ('' or "" or ``) is an escaped quote, not the end.
    private static int quoted(String sql, int start, char quote, Kind kind, List<Token> tokens) {
        int i = start + 1;
        while (true) {
            int end = sql.indexOf(quote, i);
            if (end < 0) {
                throw refused("Unterminated " + quote + "quoted" + quote + " text");
            }
            if (end + 1 < sql.length() && sql.charAt(end + 1) == quote) {
                i = end + 2;
                continue;
            }
            tokens.add(new Token(kind, sql.substring(start, end + 1)));
            return end + 1;
        }
    }

    private static IllegalStateException refused(String reason) {
        return new IllegalStateException("SQL refused: " + reason);
    }
}
