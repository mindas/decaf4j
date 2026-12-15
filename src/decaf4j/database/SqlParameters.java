package decaf4j.database;

import com.google.common.primitives.Longs;
import decaf4j.database.SqlLexer.Type;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The parameters of a statement: each {@code ?}, and each name after a colon ({@code :id}), outside strings, quoted
 * names and comments; a cast's {@code ::} and MySQL's {@code :=} are not parameters. A named parameter used twice
 * takes one value. The statement is run as a prepared statement with each parameter a {@code ?}, its value bound.
 *
 * @param sql      the statement with every parameter a {@code ?}, as JDBC takes it
 * @param slots    the name of each {@code ?} in order: a named parameter's name, or {@code ?1}, {@code ?2} for plain ones
 */
public value record SqlParameters(String sql, List<String> slots) {

    private static final Pattern WHOLE = Pattern.compile("[+-]?\\d{1,18}");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?");

    /**
     * How a value typed for a parameter is bound: {@link #AUTO} takes {@code NULL} for null, a quoted text for that
     * text, a number for a number, {@code true} and {@code false} for booleans, and anything else as text the server
     * converts to what the place needs.
     */
    public enum Kind {
        AUTO("Auto"),
        TEXT("Text"),
        INTEGER("Integer"),
        DECIMAL("Decimal"),
        BOOLEAN("Boolean"),
        DATE("Date"),
        TIMESTAMP("Timestamp"),
        NULL("NULL");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public static Kind byName(String name) {
            for (var kind : values()) {
                if (kind.name().equalsIgnoreCase(name)) {
                    return kind;
                }
            }
            return AUTO;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * A value typed for a parameter, and how it is bound.
     */
    public value record Value(String text, Kind kind) {

        public Value {
            text = (text == null) ? "" : text;
            kind = (kind == null) ? Kind.AUTO : kind;
        }

        /**
         * The value as it reads in a statement's text, for the history and the output: quoted unless a number, NULL
         * or a boolean.
         */
        public String literal() {
            var bound = bound();
            if (bound == null) {
                return "NULL";
            }
            if ((bound instanceof Number) || (bound instanceof Boolean)) {
                return bound.toString();
            }
            return "'" + bound.toString().replace("'", "''") + "'";
        }

        /**
         * The Java value bound for it: null for NULL, else a text, number, boolean, date or date and time. Throws
         * {@link IllegalArgumentException}, saying why, when it is not of its kind.
         */
        public Object bound() {
            var trimmed = text.strip();
            return switch (kind) {
                case NULL -> null;
                case TEXT -> text;
                case INTEGER -> {
                    var number = Longs.tryParse(trimmed);
                    if (number == null) {
                        throw new IllegalArgumentException("“" + text + "” is not a whole number");
                    }
                    yield number;
                }
                case DECIMAL -> {
                    try {
                        yield new BigDecimal(trimmed);
                    } catch (NumberFormatException _) {
                        throw new IllegalArgumentException("“" + text + "” is not a number");
                    }
                }
                case BOOLEAN -> switch (trimmed.toLowerCase(Locale.ROOT)) {
                    case "true", "t", "yes", "1" -> Boolean.TRUE;
                    case "false", "f", "no", "0" -> Boolean.FALSE;
                    default -> throw new IllegalArgumentException("“" + text + "” is not true or false");
                };
                case DATE -> {
                    try {
                        yield LocalDate.parse(trimmed);
                    } catch (DateTimeParseException _) {
                        throw new IllegalArgumentException("“" + text + "” is not a date as 2026-12-31");
                    }
                }
                case TIMESTAMP -> {
                    try {
                        yield LocalDateTime.parse(trimmed.replace(' ', 'T'));
                    } catch (DateTimeParseException _) {
                        throw new IllegalArgumentException("“" + text + "” is not a date and time as 2026-12-31 23:59:00");
                    }
                }
                case AUTO -> auto(trimmed);
            };
        }

        private static Object auto(String trimmed) {
            if (trimmed.equalsIgnoreCase("null")) {
                return null;
            }
            if ((trimmed.length() >= 2) && trimmed.startsWith("'") && trimmed.endsWith("'")) {
                return trimmed.substring(1, trimmed.length() - 1).replace("''", "'");
            }
            if (WHOLE.matcher(trimmed).matches()) {
                return Long.parseLong(trimmed);
            }
            if (DECIMAL.matcher(trimmed).matches() && !trimmed.isEmpty()) {
                return new BigDecimal(trimmed);
            }
            if (trimmed.equalsIgnoreCase("true") || trimmed.equalsIgnoreCase("false")) {
                return Boolean.parseBoolean(trimmed);
            }
            return trimmed;
        }
    }

    public SqlParameters {
        slots = List.copyOf(slots);
    }

    /**
     * A statement's parameters; none when it has none, its text then as it is.
     */
    public static SqlParameters of(String statement, Dialect dialect) {
        var sql = new StringBuilder();
        var slots = new ArrayList<String>();
        var plain = 0;
        for (var token : SqlLexer.lex(statement, dialect)) {
            if (token.is(Type.PARAMETER)) {
                if (token.text().equals("?")) {
                    plain++;
                    slots.add("?" + plain);
                } else {
                    slots.add(token.text().substring(1));
                }
                sql.append('?');
            } else {
                sql.append(token.text());
            }
        }
        return slots.isEmpty() ? new SqlParameters(statement, List.of()) : new SqlParameters(sql.toString(), slots);
    }

    public boolean isEmpty() {
        return slots.isEmpty();
    }

    /**
     * The parameters a value is asked for, each once, in the order they first come.
     */
    public List<String> names() {
        return slots.stream().distinct().toList();
    }

    /**
     * Binds the values given for the names, in order of {@link #names()}, to a prepared statement of {@link #sql()}.
     * In PostgreSQL text whose kind was left to {@link Kind#AUTO} goes as a value of no stated type, so the server reads
     * it as whatever the place needs (a date, a UUID, JSON); MySQL converts text itself.
     */
    public void bind(PreparedStatement statement, List<Value> values, Dialect dialect) throws SQLException {
        var names = names();
        for (var slot = 0; slot < slots.size(); slot++) {
            var value = values.get(names.indexOf(slots.get(slot)));
            var bound = value.bound();
            var index = slot + 1;
            if (bound == null) {
                statement.setNull(index, Types.NULL);
            } else if ((bound instanceof String text) && (value.kind() == Kind.AUTO) && (dialect == Dialect.POSTGRESQL)) {
                statement.setObject(index, text, Types.OTHER);
            } else {
                statement.setObject(index, bound);
            }
        }
    }

    /**
     * The statement with each parameter replaced by its value as a literal, for the history and the output; not run.
     */
    public String shown(List<Value> values, Dialect dialect) {
        var names = names();
        var shown = new StringBuilder();
        var slot = 0;
        for (var token : SqlLexer.lex(sql, dialect)) {
            if (token.is(Type.PARAMETER) && (slot < slots.size())) {
                shown.append(values.get(names.indexOf(slots.get(slot))).literal());
                slot++;
            } else {
                shown.append(token.text());
            }
        }
        return shown.toString();
    }
}
