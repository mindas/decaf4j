package decaf4j.database;

import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.database.QueryResult.ResultColumn;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import jdk.incubator.json.Json;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNull;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * Writes rows of a result in a format to copy or save: delimited text as a {@link CsvFormat} says, JSON (an array of
 * objects, one per row), SQL {@code INSERT} statements, a Markdown table or an HTML table. The columns and rows written
 * are chosen by the caller: all of them, or those selected.
 */
public final class ResultExport {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    public enum Format {
        CSV("Delimited text (CSV, TSV…)", "csv"),
        JSON("JSON", "json"),
        SQL_INSERTS("SQL INSERT statements", "sql"),
        MARKDOWN("Markdown table", "md"),
        HTML("HTML table", "html");

        private final String label;
        private final String extension;

        Format(String label, String extension) {
            this.label = label;
            this.extension = extension;
        }

        public String extension() {
            return extension;
        }

        public static Format byName(String name) {
            for (var format : values()) {
                if (format.name().equalsIgnoreCase(name)) {
                    return format;
                }
            }
            return CSV;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * What to write and how: the format, the delimited text's settings, and for INSERT statements the table they insert
     * into and the dialect their literals and names are written in.
     */
    public value record Settings(Format format, CsvFormat csv, String table, Dialect dialect) {

        public Settings {
            format = (format == null) ? Format.CSV : format;
            csv = (csv == null) ? CsvFormat.CSV : csv;
            table = ((table == null) || table.isBlank()) ? "my_table" : table;
            dialect = (dialect == null) ? Dialect.GENERIC : dialect;
        }
    }

    private ResultExport() {
    }

    /**
     * Writes rows one at a time as they come, as an export of all of a query's rows does, so they need not all be in
     * memory: {@link #row} each, then {@link #finish}.
     *
     * <p>Identity class: it writes as rows come, counting them.
     */
    public static final class Sink {

        private final Appendable out;
        private final Settings settings;
        private final List<ResultColumn> columns;
        private int rows;

        private Sink(Appendable out, Settings settings, List<ResultColumn> columns) throws IOException {
            this.out = out;
            this.settings = settings;
            this.columns = List.copyOf(columns);
            begin();
        }

        public int rows() {
            return rows;
        }

        private void begin() throws IOException {
            switch (settings.format()) {
                case CSV -> {
                    var csv = settings.csv();
                    if (csv.header()) {
                        var names = new ArrayList<String>();
                        for (var column : columns) {
                            names.add(csv.cell(column.label()));
                        }
                        out.append(String.join(csv.separator(), names)).append(csv.lineSeparator());
                    }
                }
                case JSON -> out.append("[");
                case SQL_INSERTS -> {
                }
                case MARKDOWN -> {
                    var header = columns.stream().map(column -> markdownCell(column.label())).toList();
                    out.append("| ").append(String.join(" | ", header)).append(" |\n");
                    var rule = columns.stream().map(column -> column.isNumeric() ? "---:" : "---").toList();
                    out.append("| ").append(String.join(" | ", rule)).append(" |\n");
                }
                case HTML -> {
                    out.append("<table>\n  <thead>\n    <tr>");
                    for (var column : columns) {
                        out.append("<th>").append(HTML.escape(column.label())).append("</th>");
                    }
                    out.append("</tr>\n  </thead>\n  <tbody>\n");
                }
            }
        }

        /**
         * Writes one row, its values in the order of the sink's columns.
         */
        public void row(List<Object> row) throws IOException {
            switch (settings.format()) {
                case CSV -> {
                    var csv = settings.csv();
                    var cells = new ArrayList<String>();
                    for (var value : row) {
                        cells.add(csv.cell(value));
                    }
                    out.append(String.join(csv.separator(), cells)).append(csv.lineSeparator());
                }
                case JSON -> {
                    var object = new LinkedHashMap<String, JsonValue>();
                    for (var i = 0; i < columns.size(); i++) {
                        var label = columns.get(i).label();
                        var name = label;
                        for (var n = 2; object.containsKey(name); n++) {
                            name = label + "_" + n;
                        }
                        object.put(name, json(row.get(i)));
                    }
                    var text = Json.toDisplayString(JsonObject.of(object), "  ").replace("\n", "\n  ");
                    out.append((rows == 0) ? "\n  " : ",\n  ").append(text);
                }
                case SQL_INSERTS -> {
                    var dialect = settings.dialect();
                    var names = columns.stream().map(column -> dialect.name(column.label())).toList();
                    var literals = row.stream().map(value -> literal(value, dialect)).toList();
                    out.append("INSERT INTO ").append(qualified(settings.table(), dialect)).append(" (").append(String.join(", ", names))
                        .append(") VALUES (").append(String.join(", ", literals)).append(");\n");
                }
                case MARKDOWN -> {
                    var cells = row.stream().map(value -> markdownCell(QueryResult.format(value, "NULL"))).toList();
                    out.append("| ").append(String.join(" | ", cells)).append(" |\n");
                }
                case HTML -> {
                    out.append("    <tr>");
                    for (var value : row) {
                        out.append((value == null) ? "<td class=\"null\">" : "<td>");
                        out.append(HTML.escape(QueryResult.format(value, "NULL"))).append("</td>");
                    }
                    out.append("</tr>\n");
                }
            }
            rows++;
        }

        public void finish() throws IOException {
            switch (settings.format()) {
                case JSON -> out.append((rows == 0) ? "]\n" : "\n]\n");
                case HTML -> out.append("  </tbody>\n</table>\n");
                case CSV, SQL_INSERTS, MARKDOWN -> {
                }
            }
        }
    }

    /**
     * Starts writing rows of these columns in a format; the heading (column names, a table's opening) is written now.
     */
    public static Sink open(Appendable out, Settings settings, List<ResultColumn> columns) throws IOException {
        return new Sink(out, settings, columns);
    }

    /**
     * Writes the rows given, each a full row of the result, keeping only the columns at {@code columnIndexes}.
     */
    public static void write(Appendable out,
                             Settings settings,
                             List<ResultColumn> columns,
                             List<Integer> columnIndexes,
                             List<List<Object>> rows) throws IOException {
        var sink = open(out, settings, columnIndexes.stream().map(columns::get).toList());
        for (var row : rows) {
            var values = new ArrayList<Object>();
            for (var index : columnIndexes) {
                values.add(row.get(index));
            }
            sink.row(values);
        }
        sink.finish();
    }

    /**
     * The rows as text, for the clipboard.
     */
    public static String text(Settings settings, List<ResultColumn> columns, List<Integer> columnIndexes, List<List<Object>> rows) {
        var out = new StringBuilder();
        try {
            write(out, settings, columns, columnIndexes, rows);
        } catch (IOException e) {
            throw new IllegalStateException("A StringBuilder does not fail", e);
        }
        return out.toString();
    }

    private static JsonValue json(Object value) {
        return switch (value) {
            case null -> JsonNull.of();
            case Boolean bool -> JsonBoolean.of(bool);
            case Long number -> JsonNumber.of(number);
            case Integer number -> JsonNumber.of(number);
            case BigDecimal decimal -> JsonNumber.of(decimal.toPlainString());
            case Double number when !number.isNaN() && !number.isInfinite() -> JsonNumber.of(number);
            default -> JsonString.of(QueryResult.format(value, ""));
        };
    }

    /**
     * A table name as typed, {@code schema.table} or {@code table}, each part written as the dialect writes names.
     */
    private static String qualified(String table, Dialect dialect) {
        var parts = table.strip().split("\\.");
        var written = new ArrayList<String>();
        for (var part : parts) {
            var name = part.strip();
            var quoted = (name.length() >= 2) &&
                ((name.startsWith("\"") && name.endsWith("\"")) || (name.startsWith("`") && name.endsWith("`")));
            written.add(quoted ? name : dialect.name(name));
        }
        return String.join(".", written);
    }

    /**
     * A value as a SQL literal in a dialect.
     */
    public static String literal(Object value, Dialect dialect) {
        return switch (value) {
            case null -> "NULL";
            case Boolean bool -> bool ? "TRUE" : "FALSE";
            case Number _ -> QueryResult.format(value, "NULL");
            case byte[] bytes -> {
                var hex = QueryResult.format(bytes, "").substring(2);
                yield (dialect == Dialect.POSTGRESQL) ? "'\\x" + hex.toLowerCase(Locale.ROOT) + "'::bytea" : "X'" + hex + "'";
            }
            default -> {
                var text = value.toString().replace("'", "''");
                if (dialect.backslashEscapes()) {
                    text = text.replace("\\", "\\\\");
                }
                yield "'" + text + "'";
            }
        };
    }

    private static String markdownCell(String text) {
        return text.replace("\\", "\\\\").replace("|", "\\|").replace("\r\n", "<br>").replace("\n", "<br>");
    }
}
