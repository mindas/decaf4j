package decaf4j.database;

import java.math.BigDecimal;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The rows a query gave, as far as they were fetched: its columns, its rows (each a list of values, {@code null} for
 * SQL NULL), whether the server had more than were fetched, how long running it and fetching its rows took, and the
 * warnings and notices the server sent with it. Values are read as Java values: whole numbers as {@code Long},
 * decimals as {@code BigDecimal}, floating point as {@code Double}, booleans as {@code Boolean}, binary as
 * {@code byte[]}, and everything else (text, dates and times, JSON, arrays, UUIDs) as the text the driver gives, so
 * they show as the server writes them.
 */
public value record QueryResult(String statement,
                                List<ResultColumn> columns,
                                List<List<Object>> rows,
                                boolean more,
                                Duration executed,
                                Duration fetched,
                                List<String> warnings) {

    /**
     * The most characters read of one text value, and bytes of a binary one: a value is for looking at, not for
     * moving a file's worth of data into the grid.
     */
    public static final int VALUE_LIMIT = 1 << 20;

    /**
     * One column of a result: its label (what the query named it), the column and table it comes from when the driver
     * says, the server's type name and JDBC type, and whether it may be null.
     */
    public value record ResultColumn(String label,
                                     String name,
                                     String table,
                                     String schema,
                                     String typeName,
                                     int jdbcType,
                                     int precision,
                                     int scale,
                                     boolean nullable,
                                     boolean autoIncrement) {

        public boolean isNumeric() {
            return switch (jdbcType) {
                case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT, Types.DECIMAL, Types.NUMERIC, Types.REAL,
                     Types.FLOAT, Types.DOUBLE -> true;
                default -> false;
            };
        }
    }

    public QueryResult {
        columns = List.copyOf(columns);
        rows = Collections.unmodifiableList(new ArrayList<>(rows));
        warnings = List.copyOf(warnings);
    }

    /**
     * Reads a result set's columns and up to {@code limit} rows (all when {@code limit} is 0 or less); {@code more}
     * says whether there was another row after them.
     */
    public static QueryResult read(String statement,
                                   ResultSet results,
                                   int limit,
                                   Duration executed,
                                   List<String> warnings) throws SQLException {
        var started = System.nanoTime();
        var columns = columns(results);
        var count = columns.size();
        var rows = new ArrayList<List<Object>>();
        var more = false;
        while (results.next()) {
            if ((limit > 0) && (rows.size() >= limit)) {
                more = true;
                break;
            }
            rows.add(row(results, columns));
        }
        var fetched = Duration.ofNanos(System.nanoTime() - started);
        return new QueryResult(statement, columns, rows, more, executed, fetched, warnings);
    }

    /**
     * The current row's values.
     */
    public static List<Object> row(ResultSet results, List<ResultColumn> columns) throws SQLException {
        var row = new Object[columns.size()];
        for (var i = 0; i < row.length; i++) {
            row[i] = value(results, i + 1, columns.get(i));
        }
        return Collections.unmodifiableList(Arrays.asList(row));
    }

    /**
     * A result set's columns.
     */
    public static List<ResultColumn> columns(ResultSet results) throws SQLException {
        var meta = results.getMetaData();
        var count = meta.getColumnCount();
        var columns = new ArrayList<ResultColumn>();
        for (var index = 1; index <= count; index++) {
            var i = index;
            columns.add(new ResultColumn(
                orEmpty(meta.getColumnLabel(i)),
                orEmpty(meta.getColumnName(i)),
                orEmpty(safe(() -> meta.getTableName(i))),
                orEmpty(safe(() -> orEmpty(meta.getSchemaName(i)).isEmpty() ? meta.getCatalogName(i) : meta.getSchemaName(i))),
                orEmpty(meta.getColumnTypeName(i)),
                meta.getColumnType(i),
                safeInt(() -> meta.getPrecision(i)),
                safeInt(() -> meta.getScale(i)),
                meta.isNullable(i) != ResultSetMetaData.columnNoNulls,
                safeBoolean(() -> meta.isAutoIncrement(i))
            ));
        }
        return columns;
    }

    /**
     * One value of the current row, as the class says values are read.
     */
    public static Object value(ResultSet results, int index, ResultColumn column) throws SQLException {
        var value = switch (column.jdbcType()) {
            case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT -> wholeNumber(results, index);
            case Types.DECIMAL, Types.NUMERIC -> results.getBigDecimal(index);
            case Types.REAL, Types.FLOAT, Types.DOUBLE -> results.getDouble(index);
            case Types.BOOLEAN -> results.getBoolean(index);
            case Types.BIT -> (column.precision() <= 1) ? results.getBoolean(index) : results.getString(index);
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY -> limited(results.getBytes(index));
            case Types.BLOB -> blob(results.getBlob(index));
            case Types.CLOB, Types.NCLOB -> clob(results.getClob(index));
            default -> text(results, index);
        };
        return results.wasNull() ? null : value;
    }

    private static Object wholeNumber(ResultSet results, int index) throws SQLException {
        // An unsigned BIGINT can be past a long's range.
        var decimal = results.getBigDecimal(index);
        if (decimal == null) {
            return null;
        }
        try {
            return decimal.longValueExact();
        } catch (ArithmeticException _) {
            return decimal;
        }
    }

    private static String text(ResultSet results, int index) throws SQLException {
        String text;
        try {
            text = results.getString(index);
        } catch (SQLException e) {
            // A value the driver cannot give as text, such as MySQL's zero date with some settings.
            var object = results.getObject(index);
            text = (object == null) ? null : object.toString();
        }
        if ((text != null) && (text.length() > VALUE_LIMIT)) {
            return text.substring(0, VALUE_LIMIT);
        }
        return text;
    }

    private static byte[] limited(byte[] bytes) {
        return ((bytes == null) || (bytes.length <= VALUE_LIMIT)) ? bytes : Arrays.copyOf(bytes, VALUE_LIMIT);
    }

    private static byte[] blob(Blob blob) throws SQLException {
        if (blob == null) {
            return null;
        }
        return blob.getBytes(1, (int) Math.min(blob.length(), VALUE_LIMIT));
    }

    private static String clob(Clob clob) throws SQLException {
        if (clob == null) {
            return null;
        }
        return clob.getSubString(1, (int) Math.min(clob.length(), VALUE_LIMIT));
    }

    /**
     * A value as text, as the grid, the clipboard and CSV show it: null as {@code null}, binary as hexadecimal after
     * {@code 0x}, a decimal without an exponent, anything else as it was read.
     */
    public static String format(Object value, String nullText) {
        return switch (value) {
            case null -> nullText;
            case byte[] bytes -> hex(bytes);
            case BigDecimal decimal -> decimal.toPlainString();
            case Double number when (number == Math.rint(number)) && (Math.abs(number) < 1e15) -> String.valueOf(number.longValue());
            case Double number -> number.toString();
            default -> value.toString();
        };
    }

    private static String hex(byte[] bytes) {
        var text = new StringBuilder("0x");
        var shown = Math.min(bytes.length, 4096);
        for (var i = 0; i < shown; i++) {
            text.append(String.format("%02X", bytes[i]));
        }
        if (shown < bytes.length) {
            text.append("…");
        }
        return text.toString();
    }

    public int rowCount() {
        return rows.size();
    }

    public QueryResult withRows(List<List<Object>> newRows, boolean newMore) {
        return new QueryResult(statement, columns, newRows, newMore, executed, fetched, warnings);
    }

    @FunctionalInterface
    private interface Read<T> {
        T get() throws SQLException;
    }

    private static String safe(Read<String> read) {
        try {
            return read.get();
        } catch (SQLException | RuntimeException _) {
            return "";
        }
    }

    private static int safeInt(Read<Integer> read) {
        try {
            return read.get();
        } catch (SQLException | RuntimeException _) {
            return 0;
        }
    }

    private static boolean safeBoolean(Read<Boolean> read) {
        try {
            return read.get();
        } catch (SQLException | RuntimeException _) {
            return false;
        }
    }

    private static String orEmpty(String text) {
        return (text == null) ? "" : text;
    }
}
