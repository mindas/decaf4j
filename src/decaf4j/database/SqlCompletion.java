package decaf4j.database;

import decaf4j.database.DatabaseObjects.Column;
import decaf4j.database.DatabaseObjects.Table;
import decaf4j.database.SqlLexer.Token;
import decaf4j.database.SqlLexer.Type;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What fits at the caret in SQL, from what the database holds: after {@code FROM}, {@code JOIN}, {@code UPDATE},
 * {@code INTO} and the like, its tables and schemas; after {@code alias.} or {@code table.}, that table's columns;
 * after {@code schema.}, its tables; elsewhere in a statement, the columns of the tables it names, their aliases,
 * functions and keywords. Tables are found in the whole statement, so columns are offered in a {@code SELECT} list
 * written before its {@code FROM}.
 */
public final class SqlCompletion {

    /**
     * What completion knows of the database, as far as it has been read: what is not read yet is empty, and asking
     * for it may have it read for the next time.
     */
    public interface Catalog {
        List<String> schemas();

        /**
         * The schema names without one are looked in.
         */
        String defaultSchema();

        List<Table> tables(String schema);

        List<Column> columns(String schema, String table);
    }

    public enum Kind {
        SCHEMA,
        TABLE,
        VIEW,
        COLUMN,
        ALIAS,
        FUNCTION,
        KEYWORD
    }

    /**
     * One thing offered: {@code name} is what typing filters on, {@code insert} replaces what was typed, the caret
     * going {@code caret} characters into it; a lower {@code rank} comes first among equal matches.
     */
    public value record Item(String name, String insert, int caret, String detail, Kind kind, int rank) {
    }

    /**
     * What is offered, unfiltered, and where the name being typed starts.
     */
    public value record Result(int start, List<Item> items) {

        public Result {
            items = List.copyOf(items);
        }
    }

    /**
     * A table a statement names, with the alias it gives it, if any.
     */
    value record Reference(String schema, String table, String alias) {
    }

    private static final Set<String> TABLE_CLAUSES = Set.of("from", "join", "update", "into", "table", "describe", "desc", "truncate");

    private static final Set<String> CLAUSES = Set.of(
        "select", "from", "where", "on", "group", "order", "having", "set", "values", "join", "into", "update", "by", "using",
        "limit", "returning", "and", "or", "when", "then", "else", "case"
    );

    private SqlCompletion() {
    }

    /**
     * What fits at {@code caret} in {@code text}.
     */
    public static Result complete(String text, int caret, Dialect dialect, Catalog catalog) {
        var script = SqlScript.of(text, dialect);
        var statementStart = 0;
        var statementEnd = text.length();
        for (var statement : script.statements()) {
            if (statement.start() <= caret) {
                statementStart = statement.start();
                statementEnd = statement.delimiterEnd();
            }
        }
        if (caret > statementEnd) {
            // Past the last statement's delimiter: a new statement starts.
            statementStart = caret;
            statementEnd = text.length();
        }
        var statement = text.substring(statementStart, Math.max(statementStart, statementEnd));
        var offset = caret - statementStart;
        var tokens = SqlLexer.lex(statement, dialect);
        var start = offset;
        while ((start > 0) && isNamePart(statement.charAt(start - 1))) {
            start--;
        }
        var typed = statement.substring(start, offset);
        var lower = !typed.isEmpty() && typed.equals(typed.toLowerCase(Locale.ROOT));
        var before = codeBefore(tokens, start);
        var qualifier = new ArrayList<String>();
        var at = before.size() - 1;
        while ((at >= 1) && before.get(at).text().equals(".") && isName(before.get(at - 1))) {
            qualifier.addFirst(before.get(at - 1).name());
            at -= 2;
        }
        var previous = (at >= 0) ? before.get(at) : null;
        var references = references(tokens, dialect, catalog);
        var items = new ArrayList<Item>();
        if (!qualifier.isEmpty()) {
            qualified(qualifier, references, dialect, catalog, items);
        } else if (inTablePlace(before, at)) {
            tablesAndSchemas(catalog, dialect, items);
            keywords(lower, items);
        } else if (afterTable(before, at)) {
            keywords(lower, items);
        } else {
            for (var reference : references) {
                for (var column : catalog.columns(reference.schema(), reference.table())) {
                    var name = dialect.name(column.name());
                    items.add(new Item(column.name(), name, name.length(), column.typeText() + " · " + reference.table(), Kind.COLUMN, 0));
                }
                if (!reference.alias().isEmpty()) {
                    items.add(new Item(reference.alias(), reference.alias(), reference.alias().length(), reference.table(), Kind.ALIAS, 1));
                }
            }
            if ((previous == null) || previous.isWord("select") || (references.isEmpty() && !CLAUSES.contains(word(previous)))) {
                tablesAndSchemas(catalog, dialect, items);
            }
            for (var function : SqlKeywords.FUNCTIONS) {
                var name = lower ? function : function.toUpperCase(Locale.ROOT);
                items.add(new Item(name, name + "()", name.length() + 1, "function", Kind.FUNCTION, 2));
            }
            keywords(lower, items);
        }
        return new Result(statementStart + start, dedupe(items));
    }

    private static void qualified(List<String> qualifier, List<Reference> references, Dialect dialect, Catalog catalog, List<Item> items) {
        var last = qualifier.getLast();
        if (qualifier.size() == 1) {
            for (var reference : references) {
                if (last.equalsIgnoreCase(reference.alias()) || (reference.alias().isEmpty() && last.equalsIgnoreCase(reference.table()))) {
                    columns(catalog, dialect, reference.schema(), reference.table(), items);
                    return;
                }
            }
            for (var schema : catalog.schemas()) {
                if (schema.equalsIgnoreCase(last)) {
                    for (var table : catalog.tables(schema)) {
                        var name = dialect.name(table.name());
                        var itemKind = table.isView() ? Kind.VIEW : Kind.TABLE;
                        items.add(new Item(table.name(), name, name.length(), table.type().toLowerCase(Locale.ROOT), itemKind, 0));
                    }
                    return;
                }
            }
            var table = findTable(catalog, catalog.defaultSchema(), last);
            if (table != null) {
                columns(catalog, dialect, table.schema(), table.name(), items);
            }
            return;
        }
        var schema = qualifier.get(qualifier.size() - 2);
        var table = findTable(catalog, schema, last);
        if (table != null) {
            columns(catalog, dialect, table.schema(), table.name(), items);
        }
    }

    private static void columns(Catalog catalog, Dialect dialect, String schema, String table, List<Item> items) {
        for (var column : catalog.columns(schema, table)) {
            var name = dialect.name(column.name());
            items.add(new Item(column.name(), name, name.length(), column.typeText(), Kind.COLUMN, 0));
        }
    }

    private static void tablesAndSchemas(Catalog catalog, Dialect dialect, List<Item> items) {
        var schema = catalog.defaultSchema();
        for (var table : catalog.tables(schema)) {
            var name = dialect.name(table.name());
            var detail = table.type().toLowerCase(Locale.ROOT) + (schema.isEmpty() ? "" : " · " + schema);
            items.add(new Item(table.name(), name, name.length(), detail, table.isView() ? Kind.VIEW : Kind.TABLE, 0));
        }
        for (var other : catalog.schemas()) {
            if (!dialect.isSystemSchema(other) || other.equalsIgnoreCase(schema)) {
                var name = dialect.name(other);
                items.add(new Item(other, name, name.length(), "schema", Kind.SCHEMA, 1));
            }
        }
    }

    private static void keywords(boolean lower, List<Item> items) {
        for (var keyword : SqlKeywords.KEYWORDS) {
            var text = lower ? keyword.toLowerCase(Locale.ROOT) : keyword;
            items.add(new Item(text, text, text.length(), "keyword", Kind.KEYWORD, 3));
        }
    }

    private static List<Item> dedupe(List<Item> items) {
        var kept = new LinkedHashMap<String, Item>();
        for (var item : items) {
            kept.putIfAbsent(item.kind() + "\0" + item.insert(), item);
        }
        return List.copyOf(kept.values());
    }

    /**
     * Whether the place after {@code before[at]} takes a table: right after a table clause's keyword, or after a comma
     * in a {@code FROM} list.
     */
    private static boolean inTablePlace(List<Token> before, int at) {
        if (at < 0) {
            return false;
        }
        var previous = before.get(at);
        if (TABLE_CLAUSES.contains(word(previous))) {
            return true;
        }
        if (previous.text().equals(",")) {
            return "from".equals(clause(before, at));
        }
        return false;
    }

    /**
     * Whether the place follows a table's name in a table clause, where its alias or the next keyword goes.
     */
    private static boolean afterTable(List<Token> before, int at) {
        if ((at < 1) || !isName(before.get(at))) {
            return false;
        }
        var index = at - 1;
        while ((index >= 1) && before.get(index).text().equals(".") && isName(before.get(index - 1))) {
            index -= 2;
        }
        return (index >= 0) && (TABLE_CLAUSES.contains(word(before.get(index))) ||
            (before.get(index).text().equals(",") && "from".equals(clause(before, index))));
    }

    /**
     * The clause keyword nearest before a place, lower case, or null.
     */
    private static String clause(List<Token> before, int at) {
        var depth = 0;
        for (var i = at; i >= 0; i--) {
            var token = before.get(i);
            if (token.text().equals(")")) {
                depth++;
            } else if (token.text().equals("(")) {
                if (depth == 0) {
                    return null;
                }
                depth--;
            } else if ((depth == 0) && CLAUSES.contains(word(token))) {
                return word(token);
            }
        }
        return null;
    }

    /**
     * The tables a statement names after its table clauses, with their aliases: {@code FROM shop.orders o},
     * {@code JOIN customers AS c}, {@code UPDATE t}. A name the catalog does not know is kept, in the default schema.
     */
    static List<Reference> references(List<Token> tokens, Dialect dialect, Catalog catalog) {
        var code = tokens.stream().filter(Token::isCode).toList();
        var found = new ArrayList<Reference>();
        var inFrom = false;
        for (var i = 0; i < code.size(); i++) {
            var token = code.get(i);
            var word = word(token);
            var startsTable = TABLE_CLAUSES.contains(word) || (inFrom && token.text().equals(","));
            if (CLAUSES.contains(word)) {
                inFrom = word.equals("from") || word.equals("join");
            }
            if (!startsTable || (i + 1 >= code.size()) || !isName(code.get(i + 1))) {
                continue;
            }
            var parts = new ArrayList<String>();
            var j = i + 1;
            parts.add(code.get(j).name());
            while ((j + 2 < code.size()) && code.get(j + 1).text().equals(".") && isName(code.get(j + 2))) {
                parts.add(code.get(j + 2).name());
                j += 2;
            }
            var alias = "";
            var next = j + 1;
            if ((next < code.size()) && code.get(next).isWord("as")) {
                next++;
            }
            if ((next < code.size()) && isName(code.get(next)) && !CLAUSES.contains(word(code.get(next))) && !isKeyword(code.get(next))) {
                alias = code.get(next).name();
            }
            var table = parts.getLast();
            var schema = (parts.size() >= 2) ? parts.get(parts.size() - 2) : catalog.defaultSchema();
            var known = findTable(catalog, schema, table);
            if (known != null) {
                found.add(new Reference(known.schema(), known.name(), alias));
            } else {
                found.add(new Reference(schema, table, alias));
            }
        }
        return found;
    }

    private static Table findTable(Catalog catalog, String schema, String name) {
        for (var table : catalog.tables(schema)) {
            if (table.name().equalsIgnoreCase(name)) {
                return table;
            }
        }
        return null;
    }

    private static List<Token> codeBefore(List<Token> tokens, int offset) {
        var code = new ArrayList<Token>();
        for (var token : tokens) {
            if (token.start() >= offset) {
                break;
            }
            if (token.isCode()) {
                code.add(token);
            }
        }
        return code;
    }

    private static boolean isName(Token token) {
        return (token.is(Type.WORD) && !isKeyword(token)) || token.is(Type.QUOTED_NAME);
    }

    private static final Set<String> NOT_NAMES = Set.of(
        "select", "from", "where", "join", "left", "right", "inner", "outer", "full", "cross", "on", "using", "group", "order",
        "by", "having", "limit", "offset", "union", "intersect", "except", "set", "values", "into", "update", "delete", "insert",
        "as", "and", "or", "not", "natural", "lateral", "returning", "window", "for", "with", "table"
    );

    private static boolean isKeyword(Token token) {
        return token.is(Type.WORD) && NOT_NAMES.contains(token.text().toLowerCase(Locale.ROOT));
    }

    private static String word(Token token) {
        return ((token != null) && token.is(Type.WORD)) ? token.text().toLowerCase(Locale.ROOT) : "";
    }

    private static boolean isNamePart(char c) {
        return Character.isLetterOrDigit(c) || (c == '_') || (c == '$');
    }

    /**
     * The tables a statement names, by alias (or name when it has none), for tests and the console's column hints.
     */
    public static Map<String, String> aliases(String statement, Dialect dialect, Catalog catalog) {
        var map = new LinkedHashMap<String, String>();
        for (var reference : references(SqlLexer.lex(statement, dialect), dialect, catalog)) {
            map.put(reference.alias().isEmpty() ? reference.table() : reference.alias(), reference.schema() + "." + reference.table());
        }
        return map;
    }
}
