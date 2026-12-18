package decaf4j.database;

import java.util.Locale;
import java.util.Set;

/**
 * The SQL a server speaks, as far as decaf4j needs to know it: how names are quoted, which comments and strings its
 * lexer has, which schemas are the server's own, and how a statement's plan is asked for. Told from what the driver
 * says the server is once connected, so a MySQL profile on a MariaDB server speaks MariaDB.
 */
public enum Dialect {
    POSTGRESQL,
    MYSQL,
    MARIADB,
    GENERIC;

    private static final Set<String> POSTGRESQL_SYSTEM = Set.of("pg_catalog", "information_schema");
    private static final Set<String> MYSQL_SYSTEM = Set.of("information_schema", "mysql", "performance_schema", "sys");

    /**
     * The dialect of a server, from the product name and version its driver reports.
     */
    public static Dialect of(String productName, String productVersion) {
        var name = (productName == null) ? "" : productName.toLowerCase(Locale.ROOT);
        var version = (productVersion == null) ? "" : productVersion.toLowerCase(Locale.ROOT);
        if (name.contains("postgres") || name.contains("redshift")) {
            return POSTGRESQL;
        }
        if (name.contains("mariadb") || version.contains("mariadb")) {
            return MARIADB;
        }
        if (name.contains("mysql")) {
            return MYSQL;
        }
        return GENERIC;
    }

    /**
     * The dialect expected of a kind of database before connecting, as for highlighting a file.
     */
    public static Dialect of(DatabaseKind kind) {
        return switch (kind) {
            case POSTGRESQL -> POSTGRESQL;
            case MYSQL -> MYSQL;
            case MARIADB -> MARIADB;
            case OTHER -> GENERIC;
        };
    }

    public boolean isMySqlFamily() {
        return (this == MYSQL) || (this == MARIADB);
    }

    /**
     * Whether its databases are what JDBC calls catalogs, as in MySQL, where a "schema" is a database; else schemas.
     */
    public boolean schemasAreCatalogs() {
        return isMySqlFamily();
    }

    /**
     * Whether {@code #} starts a comment that runs to the end of the line.
     */
    boolean hashComments() {
        return isMySqlFamily();
    }

    /**
     * Whether a backslash escapes the next character in a string.
     */
    boolean backslashEscapes() {
        return isMySqlFamily();
    }

    /**
     * Whether {@code "…"} is a string, as in MySQL by default, rather than a quoted name.
     */
    boolean doubleQuotedStrings() {
        return isMySqlFamily();
    }

    /**
     * Whether {@code $tag$…$tag$} quotes a string.
     */
    boolean dollarQuotes() {
        return this == POSTGRESQL;
    }

    /**
     * Whether block comments nest.
     */
    boolean nestedComments() {
        return this == POSTGRESQL;
    }

    /**
     * A name quoted as the dialect quotes names, quotes inside it doubled.
     */
    public String quote(String name) {
        if (isMySqlFamily()) {
            return "`" + name.replace("`", "``") + "`";
        }
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    /**
     * A name as it may be written in a statement: bare when it is a plain lower-case name (or, in MySQL, any plain
     * name) that is not a keyword, quoted otherwise.
     */
    public String name(String name) {
        var plain = name.matches(isMySqlFamily() ? "[A-Za-z_][A-Za-z0-9_$]*" : "[a-z_][a-z0-9_$]*");
        return (plain && !SqlKeywords.isReserved(name)) ? name : quote(name);
    }

    /**
     * Whether a schema (or MySQL database) is one of the server's own, hidden in the database panel unless asked for.
     */
    public boolean isSystemSchema(String schema) {
        var name = schema.toLowerCase(Locale.ROOT);
        return switch (this) {
            case POSTGRESQL -> POSTGRESQL_SYSTEM.contains(name) || name.startsWith("pg_toast") || name.startsWith("pg_temp_");
            case MYSQL, MARIADB -> MYSQL_SYSTEM.contains(name);
            case GENERIC -> name.equals("information_schema") || name.equals("sys");
        };
    }

    /**
     * Whether the server can show a statement's plan.
     */
    public boolean explains() {
        return this != GENERIC;
    }

    /**
     * The statement that asks for a statement's plan as JSON (or, for MySQL's EXPLAIN ANALYZE, as its tree text);
     * {@code analyze} runs the statement too, timing each step. Null when the dialect has no plans.
     */
    public String explain(String statement, boolean analyze) {
        return switch (this) {
            case POSTGRESQL -> (analyze ? "EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) " : "EXPLAIN (FORMAT JSON) ") + statement;
            case MYSQL -> (analyze ? "EXPLAIN ANALYZE " : "EXPLAIN FORMAT=JSON ") + statement;
            case MARIADB -> (analyze ? "ANALYZE FORMAT=JSON " : "EXPLAIN FORMAT=JSON ") + statement;
            case GENERIC -> null;
        };
    }

    /**
     * The statement that has the server stop this connection's statements after {@code seconds}, whether or not
     * decaf4j is still there to cancel them; null when the dialect has no such setting. MySQL's limit holds for
     * {@code SELECT}s only; MariaDB's and PostgreSQL's for every statement.
     */
    public String timeLimit(int seconds) {
        return switch (this) {
            case POSTGRESQL -> "SET statement_timeout = " + (seconds * 1000L);
            case MYSQL -> "SET SESSION max_execution_time = " + (seconds * 1000L);
            case MARIADB -> "SET SESSION max_statement_time = " + seconds;
            case GENERIC -> null;
        };
    }

    /**
     * The query that gives the server's id for this connection, as its process list shows it; null when the dialect
     * has none.
     */
    public String connectionIdQuery() {
        return switch (this) {
            case POSTGRESQL -> "SELECT pg_backend_pid()";
            case MYSQL, MARIADB -> "SELECT CONNECTION_ID()";
            case GENERIC -> null;
        };
    }

    /**
     * The statement that stops the statement another connection of the same user is running, leaving that connection
     * open; null when the dialect has none.
     */
    public String stopStatementOf(long connectionId) {
        return switch (this) {
            case POSTGRESQL -> "SELECT pg_cancel_backend(" + connectionId + ")";
            case MYSQL, MARIADB -> "KILL QUERY " + connectionId;
            case GENERIC -> null;
        };
    }
}
