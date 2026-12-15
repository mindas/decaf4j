package decaf4j.database;

import decaf4j.database.SqlLexer.Token;
import decaf4j.database.SqlLexer.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * A SQL script split into its statements, at each {@code ;} that is code (not in a string, quoted name or comment). In
 * MySQL and MariaDB a {@code DELIMITER //} line changes what ends a statement, as in the {@code mysql} client, so a
 * procedure's body can hold {@code ;}; the line itself is not a statement. A statement runs from its first token that
 * is not a comment to its last before the delimiter.
 */
public value record SqlScript(String text, List<Statement> statements) {

    /**
     * One statement: its text and where it is in the script, {@code end} before its delimiter and
     * {@code delimiterEnd} after it (both {@code end} when there is none, as for the last).
     */
    public value record Statement(String text, int start, int end, int delimiterEnd) {
    }

    private static final Set<String> READING = Set.of(
        "select", "show", "describe", "desc", "values", "table", "set", "use", "begin", "start", "commit", "rollback",
        "savepoint", "release", "reset", "fetch", "help", "check", "checksum", "listen", "unlisten", "end", "abort"
    );

    private static final Set<String> CHANGING = Set.of(
        "insert", "update", "delete", "merge", "replace", "upsert", "create", "alter", "drop", "truncate", "grant",
        "revoke", "rename", "call", "do", "copy", "lock", "load", "vacuum", "reindex", "cluster", "refresh", "comment"
    );

    public SqlScript {
        statements = List.copyOf(statements);
    }

    public static SqlScript of(String text, Dialect dialect) {
        var tokens = SqlLexer.lex(text, dialect);
        var statements = new ArrayList<Statement>();
        var delimiter = ";";
        var start = -1;
        var lastEnd = -1;
        var i = 0;
        while (i < tokens.size()) {
            var token = tokens.get(i);
            if (!token.isCode()) {
                i++;
                continue;
            }
            if ((start < 0) && dialect.isMySqlFamily() && token.isWord("DELIMITER")) {
                var lineEnd = text.indexOf('\n', token.end());
                lineEnd = (lineEnd < 0) ? text.length() : lineEnd;
                var given = text.substring(token.end(), lineEnd).strip();
                if (!given.isEmpty()) {
                    delimiter = given.split("\\s+")[0];
                }
                while ((i < tokens.size()) && (tokens.get(i).start() < lineEnd)) {
                    i++;
                }
                continue;
            }
            if (text.startsWith(delimiter, token.start())) {
                var after = token.start() + delimiter.length();
                if (start >= 0) {
                    statements.add(new Statement(text.substring(start, lastEnd), start, lastEnd, after));
                }
                start = -1;
                while ((i < tokens.size()) && (tokens.get(i).start() < after)) {
                    i++;
                }
                continue;
            }
            if (start < 0) {
                start = token.start();
            }
            lastEnd = token.end();
            i++;
        }
        if (start >= 0) {
            statements.add(new Statement(text.substring(start, lastEnd), start, lastEnd, lastEnd));
        }
        return new SqlScript(text, statements);
    }

    /**
     * The statement the caret is in or beside: the one around it (its delimiter included), else one ending earlier on
     * the caret's line or starting later on it, else the one just above when only a line break and spaces are between
     * them. Null when the caret is nowhere near a statement.
     */
    public Statement at(int caret) {
        Statement before = null;
        for (var statement : statements) {
            if ((statement.start() <= caret) && (caret <= statement.delimiterEnd())) {
                return statement;
            }
            if (statement.delimiterEnd() <= caret) {
                before = statement;
            }
        }
        if ((before != null) && !text.substring(before.delimiterEnd(), caret).contains("\n")) {
            return before;
        }
        for (var statement : statements) {
            if ((statement.start() >= caret) && !text.substring(caret, statement.start()).contains("\n")) {
                return statement;
            }
        }
        if (before != null) {
            var gap = text.substring(before.delimiterEnd(), caret);
            if (gap.isBlank() && (gap.chars().filter(c -> c == '\n').count() <= 1)) {
                return before;
            }
        }
        return null;
    }

    /**
     * The statements that overlap a range of the text, as a selection.
     */
    public List<Statement> within(int start, int end) {
        return statements.stream().filter(statement -> (statement.end() > start) && (statement.start() < end)).toList();
    }

    /**
     * Whether a statement may change data or the schema, so a read-only profile refuses it and a production one asks
     * first: anything but a query, a {@code SHOW}, an {@code EXPLAIN} that does not run what it explains, or a
     * transaction or session command. A {@code WITH} counts as a query unless an {@code INSERT}, {@code UPDATE},
     * {@code DELETE} or {@code MERGE} is among its words; what decaf4j does not know counts as a change.
     */
    public static boolean changesData(String statement, Dialect dialect) {
        var words = new ArrayList<String>();
        for (var token : SqlLexer.lex(statement, dialect)) {
            if (token.is(Type.WORD)) {
                words.add(token.text().toLowerCase(Locale.ROOT));
            } else if (token.isCode() && words.isEmpty() && !token.text().equals("(")) {
                return true;
            }
        }
        if (words.isEmpty()) {
            return false;
        }
        var first = words.getFirst();
        if (first.equals("explain")) {
            return words.contains("analyze") && words.stream().skip(1).anyMatch(CHANGING::contains);
        }
        if (first.equals("analyze")) {
            return (dialect == Dialect.MARIADB) ? words.stream().skip(1).anyMatch(CHANGING::contains) : true;
        }
        if (first.equals("with")) {
            return words.stream().anyMatch(Set.of("insert", "update", "delete", "merge")::contains);
        }
        if (first.equals("select")) {
            // SELECT … INTO a new table, or FOR UPDATE, which takes locks: a read-only server refuses those too.
            return words.contains("into") && (dialect == Dialect.POSTGRESQL);
        }
        return !READING.contains(first);
    }

    /**
     * The first word of a statement, upper case, as a result's tab names it; empty when it has none.
     */
    public static String verb(String statement, Dialect dialect) {
        for (var token : SqlLexer.lex(statement, dialect)) {
            if (token.is(Type.WORD)) {
                return token.text().toUpperCase(Locale.ROOT);
            }
            if (token.isCode() && !token.text().equals("(")) {
                return "";
            }
        }
        return "";
    }

    /**
     * Whether a statement changes every row of a table, an {@code UPDATE} or {@code DELETE} without a {@code WHERE}, which
     * the console asks about before running, as DataGrip does.
     */
    public static boolean unsafe(String statement, Dialect dialect) {
        var verb = verb(statement, dialect);
        if (!verb.equals("UPDATE") && !verb.equals("DELETE")) {
            return false;
        }
        for (var token : SqlLexer.lex(statement, dialect)) {
            if (token.isWord("where")) {
                return false;
            }
        }
        return true;
    }

    /**
     * A table's name as a statement gives it: its schema (blank when not given) and its name, unquoted.
     */
    public value record TableName(String schema, String name) {
    }

    /**
     * The words after a query's table that end it, as far as {@link #singleTable} is concerned.
     */
    private static final Set<String> AFTER_TABLE = Set.of("where", "order", "limit", "offset", "fetch", "for");

    /**
     * The table a plain query reads all its rows from, so its result can be edited: {@code SELECT … FROM [schema.]table
     * [alias]}, then nothing but {@code WHERE}, {@code ORDER BY}, {@code LIMIT}, {@code OFFSET} and the like; null for
     * a join, a subquery, a grouping, {@code DISTINCT} or a union.
     */
    public static TableName singleTable(String statement, Dialect dialect) {
        var code = new ArrayList<Token>();
        for (var token : SqlLexer.lex(statement, dialect)) {
            if (token.isCode() && !token.text().equals(";")) {
                code.add(token);
            }
        }
        if (code.isEmpty() || !code.getFirst().isWord("select")) {
            return null;
        }
        var from = -1;
        for (var i = 1; i < code.size(); i++) {
            var token = code.get(i);
            for (var refused : List.of("select", "distinct", "group", "having", "union", "intersect", "except", "join", "window")) {
                if (token.isWord(refused)) {
                    return null;
                }
            }
            if ((from < 0) && token.isWord("from")) {
                from = i;
            }
        }
        if ((from < 0) || (from + 1 >= code.size()) || !isName(code.get(from + 1))) {
            return null;
        }
        var next = from + 2;
        var schema = "";
        var name = code.get(from + 1).name();
        if ((next + 1 < code.size()) && code.get(next).text().equals(".") && isName(code.get(next + 1))) {
            schema = name;
            name = code.get(next + 1).name();
            next += 2;
        }
        if ((next < code.size()) && code.get(next).isWord("as")) {
            next++;
        }
        if ((next < code.size()) && isName(code.get(next)) && !AFTER_TABLE.contains(code.get(next).text().toLowerCase(Locale.ROOT))) {
            next++;
        }
        if ((next < code.size()) && !AFTER_TABLE.contains(code.get(next).text().toLowerCase(Locale.ROOT))) {
            return null;
        }
        return new TableName(schema, name);
    }

    private static boolean isName(Token token) {
        return token.is(Type.WORD) || token.is(Type.QUOTED_NAME);
    }
}
