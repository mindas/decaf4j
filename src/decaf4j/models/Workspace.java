package decaf4j.models;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * The files a project had open in its window, in the order of their tabs, each with its caret, and the one chosen; kept
 * in the project's {@link ProjectFolder} as {@code workspace.json}, so opening the project again opens them again:
 *
 * <pre>
 * {
 *   "version": 1,
 *   "files": [
 *     {"path": "src/app/Shop.java", "line": 12, "column": 5},
 *     {"path": "/home/me/.cache/decaf4j/sources/List.java", "line": 1, "column": 1}
 *   ],
 *   "selected": "src/app/Shop.java"
 * }
 * </pre>
 *
 * A file in the project is named by its path from the project's folder, so the project can move; one outside it, such
 * as a library's source, by its absolute path. Lines and columns count from 1, as the status bar shows them. The file is
 * one person's: the {@code .gitignore} decaf4j writes in the folder leaves it out of version control.
 */
public value record Workspace(List<OpenFile> files, Path selected) {

    public static final int VERSION = 1;

    public static final String FILE_NAME = "workspace.json";

    public static final Workspace EMPTY = new Workspace(List.of(), null);

    /**
     * An open file, by its absolute path, and its caret.
     */
    public value record OpenFile(Path file, Pos caret) {

        public OpenFile {
            file = file.toAbsolutePath().normalize();
        }
    }

    public Workspace {
        files = List.copyOf(files);
        selected = (selected == null) ? null : selected.toAbsolutePath().normalize();
    }

    public static Path location(Path project) {
        return ProjectFolder.file(project, FILE_NAME);
    }

    /**
     * What a project had open, or nothing when it has no such file or the file cannot be read.
     */
    public static Workspace load(Path project) {
        var file = location(project);
        if (!Files.isRegularFile(file)) {
            return EMPTY;
        }
        try {
            return fromJson(project, JsonData.read(file));
        } catch (IOException | RuntimeException _) {
            return EMPTY;
        }
    }

    /**
     * Keeps what a project has open in its {@code .decaf4j} folder, creating the folder when it is not there.
     */
    public void save(Path project) throws IOException {
        ProjectFolder.create(project);
        JsonData.write(location(project), toJson(project));
    }

    public JsonObject toJson(Path project) {
        var root = project.toAbsolutePath().normalize();
        var items = new ArrayList<JsonValue>();
        for (var open : files) {
            var each = new LinkedHashMap<String, JsonValue>();
            each.put("path", JsonString.of(name(root, open.file())));
            each.put("line", JsonNumber.of(open.caret().line() + 1));
            each.put("column", JsonNumber.of(open.caret().column() + 1));
            items.add(JsonData.object(each));
        }
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("version", JsonNumber.of(VERSION));
        json.put("files", JsonArray.of(items));
        json.put("selected", (selected == null) ? null : JsonString.of(name(root, selected)));
        return JsonData.object(json);
    }

    /**
     * What a file holds; files without a path, or whose path is not one, are left out, and a missing line or column is
     * the first.
     */
    public static Workspace fromJson(Path project, JsonValue json) {
        var root = project.toAbsolutePath().normalize();
        var files = new ArrayList<OpenFile>();
        for (var item : JsonData.list(json, "files")) {
            var path = path(root, JsonData.string(item, "path", ""));
            if (path != null) {
                var line = Math.max(1, JsonData.integer(item, "line", 1)) - 1;
                var column = Math.max(1, JsonData.integer(item, "column", 1)) - 1;
                files.add(new OpenFile(path, new Pos(line, column)));
            }
        }
        return new Workspace(files, path(root, JsonData.string(json, "selected", "")));
    }

    private static String name(Path root, Path file) {
        return file.startsWith(root) ? root.relativize(file).toString().replace('\\', '/') : file.toString();
    }

    private static Path path(Path root, String name) {
        if (name.isBlank()) {
            return null;
        }
        try {
            return root.resolve(name).normalize();
        } catch (InvalidPathException _) {
            return null;
        }
    }
}
