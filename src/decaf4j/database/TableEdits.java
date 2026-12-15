package decaf4j.database;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Edits made to a table's rows in the result grid, turned into the statements that make them: an {@code UPDATE} of the
 * changed columns of each changed row, an {@code INSERT} of each new row, and a {@code DELETE} of each deleted one, a
 * row found by its primary key's values as they were read. Values are bound as parameters, never written into the
 * statement; text typed into a cell goes as text the server converts to the column's type.
 */
public final class TableEdits {

    /**
     * The table edited: its schema and name, the names of the result's columns (which are the table's), and the indexes
     * of the key's columns among them.
     */
    public value record Target(String schema, String table, List<String> columns, List<Integer> key) {

        public Target {
            columns = List.copyOf(columns);
            key = List.copyOf(key);
        }
    }

    public sealed interface Edit {
    }

    /**
     * New values for some columns of a row as read, by column index.
     */
    public value record Update(List<Object> original, Map<Integer, Object> values) implements Edit {

        public Update {
            original = Collections.unmodifiableList(new ArrayList<>(original));
            values = Collections.unmodifiableMap(new TreeMap<>(values));
        }
    }

    /**
     * A new row: its values by column index; columns left out take their defaults.
     */
    public value record Insert(Map<Integer, Object> values) implements Edit {

        public Insert {
            values = Collections.unmodifiableMap(new TreeMap<>(values));
        }
    }

    public value record Delete(List<Object> original) implements Edit {

        public Delete {
            original = Collections.unmodifiableList(new ArrayList<>(original));
        }
    }

    /**
     * One statement to run, with the values to bind to its {@code ?}s in order; {@code shown} is it with the values
     * written in, for the preview and the output.
     */
    public value record Change(String sql, List<Object> values, String shown) {

        public Change {
            values = Collections.unmodifiableList(new ArrayList<>(values));
        }
    }

    private TableEdits() {
    }

    /**
     * The statements that make the edits, in order: deletes, then updates, then inserts.
     */
    public static List<Change> changes(Target target, List<Edit> edits, Dialect dialect) {
        var table = (target.schema().isBlank() ? "" : dialect.name(target.schema()) + ".") + dialect.name(target.table());
        var changes = new ArrayList<Change>();
        for (var edit : edits) {
            if (edit instanceof Delete(var original)) {
                var values = new ArrayList<Object>();
                var sql = "DELETE FROM " + table + " WHERE " + where(target, original, values, dialect);
                changes.add(change(sql, values, dialect));
            }
        }
        for (var edit : edits) {
            if ((edit instanceof Update(var original, var updated)) && !updated.isEmpty()) {
                var values = new ArrayList<Object>();
                var sets = new ArrayList<String>();
                updated.forEach((column, value) -> {
                    sets.add(dialect.name(target.columns().get(column)) + " = ?");
                    values.add(value);
                });
                var sql = "UPDATE " + table + " SET " + String.join(", ", sets) + " WHERE " + where(target, original, values, dialect);
                changes.add(change(sql, values, dialect));
            }
        }
        for (var edit : edits) {
            if (edit instanceof Insert(var inserted)) {
                var values = new ArrayList<Object>();
                var names = new ArrayList<String>();
                inserted.forEach((column, value) -> {
                    names.add(dialect.name(target.columns().get(column)));
                    values.add(value);
                });
                var placeholders = String.join(", ", names.stream().map(_ -> "?").toList());
                var sql = names.isEmpty()
                    ? defaults(table, dialect)
                    : "INSERT INTO " + table + " (" + String.join(", ", names) + ") VALUES (" + placeholders + ")";
                changes.add(change(sql, values, dialect));
            }
        }
        return changes;
    }

    private static String defaults(String table, Dialect dialect) {
        return dialect.isMySqlFamily() ? "INSERT INTO " + table + " () VALUES ()" : "INSERT INTO " + table + " DEFAULT VALUES";
    }

    private static String where(Target target, List<Object> original, List<Object> values, Dialect dialect) {
        var conditions = new ArrayList<String>();
        for (var index : target.key()) {
            var name = dialect.name(target.columns().get(index));
            var value = original.get(index);
            if (value == null) {
                conditions.add(name + " IS NULL");
            } else {
                conditions.add(name + " = ?");
                values.add(value);
            }
        }
        return String.join(" AND ", conditions);
    }

    private static Change change(String sql, List<Object> values, Dialect dialect) {
        var shown = new StringBuilder();
        var next = 0;
        for (var token : SqlLexer.lex(sql, dialect)) {
            if (token.is(SqlLexer.Type.PARAMETER) && (next < values.size())) {
                shown.append(ResultExport.literal(values.get(next), dialect));
                next++;
            } else {
                shown.append(token.text());
            }
        }
        return new Change(sql, values, shown.toString());
    }
}
