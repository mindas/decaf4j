package decaf4j.database;

import decaf4j.models.ConfigFolder;
import decaf4j.models.JsonData;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * How rows were last exported, which the export dialog starts with next time, in any project: the format, the
 * delimited text settings (separator, quoting, header row and the rest), whether to the clipboard or a file, and the
 * folder last written to. Kept in decaf4j's config folder as {@code database-export.json}.
 */
public value record ExportPreferences(ResultExport.Format format, CsvFormat csv, boolean toClipboard, String folder) {

    public static final String FILE_NAME = "database-export.json";
    private static final int VERSION = 1;

    public static final ExportPreferences DEFAULT = new ExportPreferences(ResultExport.Format.CSV, CsvFormat.CSV, false, "");

    public ExportPreferences {
        format = (format == null) ? ResultExport.Format.CSV : format;
        csv = (csv == null) ? CsvFormat.CSV : csv;
        folder = (folder == null) ? "" : folder;
    }

    public static Path location() {
        return ConfigFolder.root().resolve(FILE_NAME);
    }

    public static ExportPreferences load() {
        var file = location();
        if (!Files.isRegularFile(file)) {
            return DEFAULT;
        }
        try {
            var json = JsonData.read(file);
            return new ExportPreferences(
                ResultExport.Format.byName(JsonData.string(json, "format", "")),
                CsvFormat.fromJson(JsonData.member(json, "csv")),
                JsonData.bool(json, "toClipboard", false),
                JsonData.string(json, "folder", "")
            );
        } catch (IOException | RuntimeException _) {
            return DEFAULT;
        }
    }

    public void save() throws IOException {
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("version", JsonNumber.of(VERSION));
        json.put("format", JsonString.of(format.name().toLowerCase(Locale.ROOT)));
        json.put("csv", csv.toJson());
        json.put("toClipboard", JsonBoolean.of(toClipboard));
        json.put("folder", JsonString.of(folder));
        JsonData.write(location(), JsonData.object(json));
    }
}
