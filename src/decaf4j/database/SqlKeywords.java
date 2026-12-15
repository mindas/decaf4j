package decaf4j.database;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * SQL's words: those reserved in PostgreSQL or MySQL, which a name must be quoted to be, the keywords completion
 * offers, and common functions.
 */
public final class SqlKeywords {

    private static final Set<String> RESERVED = Set.of(
        "all", "alter", "analyze", "and", "any", "as", "asc", "between", "both", "by", "case", "cast", "check", "collate",
        "column", "constraint", "create", "cross", "current_date", "current_time", "current_timestamp", "current_user",
        "database", "default", "delete", "desc", "distinct", "drop", "else", "end", "except", "exists", "false", "fetch",
        "for", "foreign", "from", "full", "grant", "group", "having", "in", "index", "inner", "insert", "intersect",
        "interval", "into", "is", "join", "key", "leading", "left", "like", "limit", "natural", "not", "null", "offset",
        "on", "or", "order", "outer", "primary", "references", "right", "select", "set", "some", "table", "then", "to",
        "trailing", "true", "union", "unique", "update", "user", "using", "values", "when", "where", "with", "window"
    );

    /**
     * Keywords completion offers, in no order.
     */
    public static final List<String> KEYWORDS = List.of(
        "SELECT", "FROM", "WHERE", "AND", "OR", "NOT", "IN", "IS", "NULL", "LIKE", "ILIKE", "BETWEEN", "EXISTS", "AS",
        "DISTINCT", "JOIN", "LEFT JOIN", "RIGHT JOIN", "INNER JOIN", "FULL JOIN", "CROSS JOIN", "ON", "USING",
        "GROUP BY", "ORDER BY", "HAVING", "LIMIT", "OFFSET", "UNION", "UNION ALL", "INTERSECT", "EXCEPT", "CASE", "WHEN",
        "THEN", "ELSE", "END", "ASC", "DESC", "NULLS FIRST", "NULLS LAST", "WITH", "RECURSIVE", "INSERT INTO", "VALUES",
        "UPDATE", "SET", "DELETE FROM", "RETURNING", "CREATE TABLE", "CREATE INDEX", "CREATE VIEW", "ALTER TABLE",
        "DROP TABLE", "TRUNCATE", "PRIMARY KEY", "FOREIGN KEY", "REFERENCES", "DEFAULT", "UNIQUE", "CHECK",
        "CONSTRAINT", "BEGIN", "COMMIT", "ROLLBACK", "EXPLAIN", "ANALYZE", "SHOW", "DESCRIBE", "TRUE", "FALSE",
        "OVER", "PARTITION BY", "WINDOW", "FILTER", "LATERAL", "ON CONFLICT", "DO NOTHING", "DO UPDATE"
    );

    /**
     * Common functions, completed with their parentheses.
     */
    public static final List<String> FUNCTIONS = List.of(
        "count", "sum", "avg", "min", "max", "coalesce", "nullif", "greatest", "least", "lower", "upper", "length",
        "substring", "trim", "concat", "replace", "round", "floor", "ceil", "abs", "now", "current_date",
        "date_trunc", "extract", "cast", "row_number", "rank", "dense_rank", "lag", "lead", "first_value",
        "last_value", "string_agg", "array_agg", "json_agg", "jsonb_agg", "group_concat", "ifnull", "date_format",
        "to_char", "to_date", "json_extract", "jsonb_build_object", "json_object", "exists"
    );

    private SqlKeywords() {
    }

    public static boolean isReserved(String word) {
        return RESERVED.contains(word.toLowerCase(Locale.ROOT));
    }
}
