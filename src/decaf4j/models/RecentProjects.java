package decaf4j.models;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * The project folders opened lately, most recent first, at most {@link #MAX} of them, and those that were open when
 * decaf4j last ended, to open again when it starts; kept in {@code recent-projects.json} in the config folder:
 *
 * <pre>
 * {
 *   "version": 1,
 *   "projects": ["/home/me/shop", "/home/me/tools"],
 *   "open": ["/home/me/shop"]
 * }
 * </pre>
 *
 * Opening a project puts it first, moving it up if it was listed, and the oldest goes once there are more than
 * {@link #MAX}. Paths are absolute.
 */
public value record RecentProjects(List<Path> projects, List<Path> open) {

    public static final int VERSION = 1;

    /**
     * The most projects listed.
     */
    public static final int MAX = 10;

    public static final RecentProjects EMPTY = new RecentProjects(List.of(), List.of());

    public RecentProjects {
        projects = normalized(projects, MAX);
        open = normalized(open, Integer.MAX_VALUE);
    }

    public static Path location() {
        return ConfigFolder.root().resolve("recent-projects.json");
    }

    /**
     * The projects kept, or none when there are none or the file cannot be read: losing the list is no reason to stop
     * decaf4j from starting.
     */
    public static RecentProjects load() {
        var file = location();
        if (!Files.isRegularFile(file)) {
            return EMPTY;
        }
        try {
            return fromJson(JsonData.read(file));
        } catch (IOException | RuntimeException _) {
            return EMPTY;
        }
    }

    public void save() throws IOException {
        JsonData.write(location(), toJson());
    }

    /**
     * The list after a project is opened: first in the list, and among those open.
     */
    public RecentProjects withOpened(Path project) {
        var path = project.toAbsolutePath().normalize();
        var listed = new ArrayList<Path>();
        listed.add(path);
        listed.addAll(projects);
        var nowOpen = new ArrayList<>(open);
        nowOpen.add(path);
        return new RecentProjects(listed, nowOpen);
    }

    /**
     * The list after a project's window is closed while decaf4j goes on: still listed, but not opened again at the next
     * start.
     */
    public RecentProjects withClosed(Path project) {
        var path = project.toAbsolutePath().normalize();
        var nowOpen = new ArrayList<>(open);
        nowOpen.remove(path);
        return new RecentProjects(projects, nowOpen);
    }

    /**
     * The list without a project, as when its folder is gone.
     */
    public RecentProjects without(Path project) {
        var path = project.toAbsolutePath().normalize();
        var listed = new ArrayList<>(projects);
        listed.remove(path);
        var nowOpen = new ArrayList<>(open);
        nowOpen.remove(path);
        return new RecentProjects(listed, nowOpen);
    }

    /**
     * The list emptied, but for the projects in {@code keep} (those open now).
     */
    public RecentProjects clearedBut(Set<Path> keep) {
        var listed = new ArrayList<Path>();
        for (var project : projects) {
            if (keep.contains(project)) {
                listed.add(project);
            }
        }
        return new RecentProjects(listed, open);
    }

    public JsonObject toJson() {
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("version", JsonNumber.of(VERSION));
        json.put("projects", paths(projects));
        json.put("open", paths(open));
        return JsonData.object(json);
    }

    /**
     * The list as a file holds it; items that are not strings or not paths are left out.
     */
    public static RecentProjects fromJson(JsonValue json) {
        return new RecentProjects(read(JsonData.list(json, "projects")), read(JsonData.list(json, "open")));
    }

    private static JsonArray paths(List<Path> paths) {
        return JsonArray.of(paths.stream().map(path -> (JsonValue) JsonString.of(path.toString())).toList());
    }

    private static List<Path> read(List<JsonValue> items) {
        var paths = new ArrayList<Path>();
        for (var item : items) {
            if (item instanceof JsonString text && !text.asString().isBlank()) {
                try {
                    var path = Path.of(text.asString());
                    if (path.isAbsolute()) {
                        paths.add(path);
                    }
                } catch (InvalidPathException _) {
                    // Not a path on this system: left out.
                }
            }
        }
        return paths;
    }

    /**
     * Absolute, normalized paths, each once (where it first comes), at most {@code limit} of them.
     */
    private static List<Path> normalized(List<Path> paths, int limit) {
        var kept = new ArrayList<Path>();
        for (var path : paths) {
            var normal = path.toAbsolutePath().normalize();
            if (!kept.contains(normal) && (kept.size() < limit)) {
                kept.add(normal);
            }
        }
        return List.copyOf(kept);
    }
}
