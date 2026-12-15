package decaf4j.database;

import decaf4j.models.JsonData;
import java.util.LinkedHashMap;
import java.util.Locale;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * How rows are written as delimited text: what separates values, what quotes them and when, how a quote inside a
 * quoted value is escaped, what ends a line, whether the column names come first, what stands for NULL, and the
 * charset and byte order mark of a file.
 */
public value record CsvFormat(String separator,
                              String quote,
                              Quoting quoting,
                              boolean backslashEscape,
                              String lineSeparator,
                              boolean header,
                              String nullText,
                              String charset,
                              boolean byteOrderMark) {

    /**
     * When a value is quoted: when it must be (it holds the separator, a quote or a line break, or starts or ends with
     * a space), always, only text (not numbers or booleans), or never.
     */
    public enum Quoting {
        AS_NEEDED("When needed"),
        ALWAYS("Always"),
        TEXT("Text values"),
        NEVER("Never");

        private final String label;

        Quoting(String label) {
            this.label = label;
        }

        public static Quoting byName(String name) {
            for (var quoting : values()) {
                if (quoting.name().equalsIgnoreCase(name)) {
                    return quoting;
                }
            }
            return AS_NEEDED;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * RFC 4180: commas, double quotes when needed, a quote doubled inside them, CRLF between lines, names first.
     */
    public static final CsvFormat CSV = new CsvFormat(",", "\"", Quoting.AS_NEEDED, false, "\r\n", true, "", "UTF-8", false);

    /**
     * Tab-separated values, as spreadsheets paste them: no quotes, LF between lines.
     */
    public static final CsvFormat TSV = new CsvFormat("\t", "", Quoting.NEVER, false, "\n", true, "", "UTF-8", false);

    /**
     * What Excel opens in locales whose decimal mark is a comma: semicolons, and a byte order mark so it reads UTF-8.
     */
    public static final CsvFormat EXCEL = new CsvFormat(";", "\"", Quoting.AS_NEEDED, false, "\r\n", true, "", "UTF-8", true);

    public CsvFormat {
        separator = (separator == null) ? "," : separator;
        quote = (quote == null) ? "" : quote;
        quoting = (quoting == null) ? Quoting.AS_NEEDED : quoting;
        lineSeparator = ((lineSeparator == null) || lineSeparator.isEmpty()) ? "\n" : lineSeparator;
        nullText = (nullText == null) ? "" : nullText;
        charset = ((charset == null) || charset.isBlank()) ? "UTF-8" : charset;
    }

    /**
     * A value as written: quoted as the format says, its quotes escaped.
     */
    public String cell(Object value) {
        var text = QueryResult.format(value, nullText);
        if ((value == null) || quote.isEmpty()) {
            return text;
        }
        var quoted = switch (quoting) {
            case ALWAYS -> true;
            case NEVER -> false;
            case TEXT -> !((value instanceof Number) || (value instanceof Boolean));
            case AS_NEEDED -> text.contains(separator) ||
                text.contains(quote) ||
                text.contains("\n") ||
                text.contains("\r") ||
                (!text.isEmpty() && (Character.isWhitespace(text.charAt(0)) || Character.isWhitespace(text.charAt(text.length() - 1))));
        };
        if (!quoted) {
            return text;
        }
        var escaped = backslashEscape ? text.replace("\\", "\\\\").replace(quote, "\\" + quote) : text.replace(quote, quote + quote);
        return quote + escaped + quote;
    }

    public JsonObject toJson() {
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("separator", JsonString.of(separator));
        json.put("quote", JsonString.of(quote));
        json.put("quoting", JsonString.of(quoting.name().toLowerCase(Locale.ROOT)));
        json.put("backslashEscape", JsonBoolean.of(backslashEscape));
        json.put("lineSeparator", JsonString.of(lineSeparator));
        json.put("header", JsonBoolean.of(header));
        json.put("nullText", JsonString.of(nullText));
        json.put("charset", JsonString.of(charset));
        json.put("byteOrderMark", JsonBoolean.of(byteOrderMark));
        return JsonData.object(json);
    }

    public static CsvFormat fromJson(JsonValue json) {
        return new CsvFormat(
            JsonData.string(json, "separator", CSV.separator),
            JsonData.string(json, "quote", CSV.quote),
            Quoting.byName(JsonData.string(json, "quoting", "")),
            JsonData.bool(json, "backslashEscape", false),
            JsonData.string(json, "lineSeparator", CSV.lineSeparator),
            JsonData.bool(json, "header", true),
            JsonData.string(json, "nullText", ""),
            JsonData.string(json, "charset", "UTF-8"),
            JsonData.bool(json, "byteOrderMark", false)
        );
    }
}
