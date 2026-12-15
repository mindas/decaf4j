package decaf4j.debug;

import com.google.common.primitives.Ints;
import decaf4j.models.ConfigFolder;
import decaf4j.models.JsonData;
import decaf4j.models.ProjectFolder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * A project's breakpoints: line breakpoints, at most one per line, and exception breakpoints, at most one per class, in
 * the order they were added. They are kept in the project's {@code .decaf4j} folder, in {@code breakpoints.json}, with
 * paths relative to the project folder, next to its run configurations.
 */
public value record Breakpoints(Set<Breakpoint> all, List<ExceptionBreakpoint> exceptions) {

    private static final String FILE = "breakpoints.json";

    /**
     * The top-level members decaf4j writes, which are not kept from the file when it leaves one out. {@code project},
     * the project folder's path, was written while the file was kept outside the project.
     */
    private static final Set<String> OWNED = Set.of("version", "project", "lines", "exceptions");

    private static final String FOLDER = "breakpoints";
    private static final String EXCEPTION = "exception";

    /**
     * The version of the JSON layout, which a later layout raises so that it can read this one.
     */
    private static final int VERSION = 1;
    private static final Comparator<Breakpoint> ORDER = Comparator.comparing((Breakpoint each) -> each.file().toString())
        .thenComparingInt(Breakpoint::line);

    public Breakpoints {
        all = Set.copyOf(all);
        exceptions = List.copyOf(exceptions);
    }

    /**
     * Line breakpoints alone.
     */
    public Breakpoints(Set<Breakpoint> all) {
        this(all, List.of());
    }

    public static Breakpoints none() {
        return new Breakpoints(Set.of(), List.of());
    }

    /**
     * The breakpoints sorted by file and line.
     */
    public List<Breakpoint> sorted() {
        var sorted = new ArrayList<Breakpoint>(all);
        sorted.sort(ORDER);
        return sorted;
    }

    /**
     * The lines of a file that have a breakpoint, counted from 1, in order.
     */
    public Set<Integer> lines(Path file) {
        var normal = file.toAbsolutePath().normalize();
        var lines = new TreeSet<Integer>();
        for (var each : all) {
            if (each.file().equals(normal)) {
                lines.add(each.line());
            }
        }
        return lines;
    }

    /**
     * The conditions of a file's breakpoints by their lines, counted from 1; an empty condition for one that always
     * stops.
     */
    public Map<Integer, String> conditions(Path file) {
        var conditions = new TreeMap<Integer, String>();
        for (var each : all) {
            if (each.file().equals(file.toAbsolutePath().normalize())) {
                conditions.put(each.line(), each.condition());
            }
        }
        return conditions;
    }

    /**
     * The breakpoint of a file's line, or null when it has none.
     */
    public Breakpoint at(Path file, int line) {
        return all.stream().filter(each -> each.isAt(file, line)).findFirst().orElse(null);
    }

    public boolean has(Path file, int line) {
        return at(file, line) != null;
    }

    /**
     * Adds a breakpoint at a line that has none, else removes it.
     */
    public Breakpoints toggle(Path file, int line) {
        var changed = new LinkedHashSet<Breakpoint>(all);
        var existing = at(file, line);
        if (existing == null) {
            changed.add(new Breakpoint(file, line));
        } else {
            changed.remove(existing);
        }
        return new Breakpoints(changed, exceptions);
    }

    /**
     * Gives the breakpoint of a line a condition, adding one when the line has none; an empty condition makes it stop
     * always.
     */
    public Breakpoints withCondition(Path file, int line, String condition) {
        var changed = new LinkedHashSet<Breakpoint>(all);
        var existing = at(file, line);
        if (existing != null) {
            changed.remove(existing);
        }
        changed.add(new Breakpoint(file, line, condition));
        return new Breakpoints(changed, exceptions);
    }

    /**
     * Adds an exception breakpoint, or replaces the one on the same class where it is.
     */
    public Breakpoints withException(ExceptionBreakpoint breakpoint) {
        var changed = new ArrayList<ExceptionBreakpoint>(exceptions);
        var index = exceptionIndex(breakpoint.className());
        if (index < 0) {
            changed.add(breakpoint);
        } else {
            changed.set(index, breakpoint);
        }
        return new Breakpoints(all, changed);
    }

    public Breakpoints withoutException(String className) {
        var changed = new ArrayList<ExceptionBreakpoint>(exceptions);
        changed.removeIf(each -> each.className().equals(className));
        return new Breakpoints(all, changed);
    }

    /**
     * The exception breakpoint on a class, or null.
     */
    public ExceptionBreakpoint exception(String className) {
        var index = exceptionIndex(className);
        return (index < 0) ? null : exceptions.get(index);
    }

    private int exceptionIndex(String className) {
        for (var i = 0; i < exceptions.size(); i++) {
            if (exceptions.get(i).className().equals(className)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Keeps a file's breakpoints on their lines as its text changes: {@code removed} lines from {@code first} (counted
     * from 0, as a document reports changes) were replaced by {@code inserted} lines. A breakpoint on a line that went
     * away goes with it; those below move up or down.
     */
    public Breakpoints linesChanged(Path file, int first, int removed, int inserted) {
        var normal = file.toAbsolutePath().normalize();
        var changed = new LinkedHashSet<Breakpoint>();
        for (var each : all) {
            if (!each.file().equals(normal)) {
                changed.add(each);
                continue;
            }
            var line = each.line() - 1;
            if (line < first + Math.min(removed, inserted)) {
                changed.add(each);
            } else if (line >= first + removed) {
                changed.add(new Breakpoint(normal, line + inserted - removed + 1, each.condition()));
            }
        }
        return new Breakpoints(changed, exceptions);
    }

    /**
     * Where a project folder's breakpoints are kept: in its {@code .decaf4j} folder.
     */
    public static Path location(Path project) {
        return ProjectFolder.file(project, FILE);
    }

    /**
     * Where an earlier decaf4j kept them, in its config folder; the file is moved to {@link #location} when read.
     */
    static Path formerLocation(Path project) {
        return ConfigFolder.projectFile(FOLDER, project, ".json");
    }

    /**
     * Where a still earlier decaf4j kept them, in its config folder as tab-separated text; it is read once and replaced
     * by {@link #location}.
     */
    static Path legacyLocation(Path project) {
        return ConfigFolder.projectFile(FOLDER, project, ".txt");
    }

    /**
     * The breakpoints kept for a project folder; none when nothing was kept. Throws, saying where, when the file cannot
     * be read or is not JSON. A file an earlier decaf4j kept is moved to JSON first.
     */
    public static Breakpoints load(Path project) throws IOException {
        var file = location(project);
        if (Files.isRegularFile(file)) {
            return fromJson(project, JsonData.read(file));
        }
        var former = formerLocation(project);
        if (Files.isRegularFile(former)) {
            var moved = fromJson(project, JsonData.read(former));
            try {
                // Copied first, so members a later decaf4j wrote are kept.
                Files.createDirectories(file.getParent());
                Files.copy(former, file);
                moved.save(project);
                Files.delete(former);
            } catch (IOException _) {
                // The project cannot be written, as when it is read-only: the file stays where it was, to be read again.
                Files.deleteIfExists(file);
            }
            return moved;
        }
        var legacy = legacyLocation(project);
        if (!Files.isRegularFile(legacy)) {
            return none();
        }
        var moved = parseLegacy(project, Files.readString(legacy));
        try {
            moved.save(project);
            Files.delete(legacy);
        } catch (IOException _) {
            // As above: read from where it was until the project can be written.
        }
        return moved;
    }

    /**
     * Keeps a project folder's breakpoints, replacing what was kept.
     */
    public void save(Path project) throws IOException {
        JsonData.write(location(project), toJson(project), OWNED);
    }

    /**
     * The breakpoints as JSON: line breakpoints by file (relative to the project folder when inside it), line and
     * condition, and exception breakpoints by class, when they stop, and condition. Empty conditions are left out.
     */
    JsonObject toJson(Path project) {
        var root = project.toAbsolutePath().normalize();
        var lines = new ArrayList<JsonValue>();
        for (var each : sorted()) {
            var file = each.file().startsWith(root) ? root.relativize(each.file()).toString().replace('\\', '/') : each.file().toString();
            var members = new LinkedHashMap<String, JsonValue>();
            members.put("file", JsonString.of(file));
            members.put("line", JsonNumber.of(each.line()));
            members.put("condition", JsonData.text(each.condition()));
            lines.add(JsonData.object(members));
        }
        var exceptionList = new ArrayList<JsonValue>();
        for (var each : exceptions) {
            var members = new LinkedHashMap<String, JsonValue>();
            members.put("class", JsonString.of(each.className()));
            members.put("caught", JsonBoolean.of(each.caught()));
            members.put("uncaught", JsonBoolean.of(each.uncaught()));
            members.put("condition", JsonData.text(each.condition()));
            exceptionList.add(JsonData.object(members));
        }
        var members = new LinkedHashMap<String, JsonValue>();
        members.put("version", JsonNumber.of(VERSION));
        members.put("lines", JsonArray.of(lines));
        members.put("exceptions", JsonArray.of(exceptionList));
        return JsonData.object(members);
    }

    /**
     * Breakpoints read from JSON, leaving out those without a file, a line or a class name that makes sense, and an
     * exception breakpoint on a class that has one already.
     */
    static Breakpoints fromJson(Path project, JsonValue json) {
        var root = project.toAbsolutePath().normalize();
        var all = new LinkedHashSet<Breakpoint>();
        for (var item : JsonData.list(json, "lines")) {
            var file = JsonData.string(item, "file", "");
            var line = JsonData.integer(item, "line", 0);
            if (!file.isBlank() && (line >= 1)) {
                try {
                    all.add(new Breakpoint(root.resolve(file), line, JsonData.string(item, "condition", "")));
                } catch (InvalidPathException _) {
                    // Not a path on this system: the others still count.
                }
            }
        }
        var exceptions = new ArrayList<ExceptionBreakpoint>();
        for (var item : JsonData.list(json, "exceptions")) {
            var className = JsonData.string(item, "class", "").strip();
            var known = exceptions.stream().anyMatch(each -> each.className().equals(className));
            if (ExceptionBreakpoint.isClassName(className) && !known) {
                var caught = JsonData.bool(item, "caught", true);
                var uncaught = JsonData.bool(item, "uncaught", true);
                exceptions.add(new ExceptionBreakpoint(className, caught, uncaught, JsonData.string(item, "condition", "")));
            }
        }
        return new Breakpoints(all, exceptions);
    }

    /**
     * Breakpoints as an earlier decaf4j kept them, one to a line with tab-separated fields. A line breakpoint: its line
     * number, its file and its condition, if any. An exception breakpoint: {@code exception}, the class, {@code caught},
     * {@code uncaught} or both joined by a comma (or {@code never}), and its condition, if any. Conditions had
     * {@code \t}, {@code \n} and {@code \\} escaped.
     */
    static Breakpoints parseLegacy(Path project, String text) {
        var root = project.toAbsolutePath().normalize();
        var all = new LinkedHashSet<Breakpoint>();
        var exceptions = new ArrayList<ExceptionBreakpoint>();
        for (var line : text.split("\n")) {
            var fields = line.split("\t", -1);
            if (line.startsWith("#") || (fields.length < 2)) {
                continue;
            }
            try {
                if (fields[0].equals(EXCEPTION) && (fields.length >= 3)) {
                    var when = List.of(fields[2].strip().split(","));
                    var className = fields[1].strip();
                    var condition = (fields.length > 3) ? unescape(fields[3]) : "";
                    var known = exceptions.stream().anyMatch(each -> each.className().equals(className));
                    if (ExceptionBreakpoint.isClassName(className) && !known) {
                        exceptions.add(new ExceptionBreakpoint(className, when.contains("caught"), when.contains("uncaught"), condition));
                    }
                    continue;
                }
                var number = Ints.tryParse(fields[0].strip());
                var condition = (fields.length > 2) ? unescape(fields[2]) : "";
                if ((number != null) && (number >= 1)) {
                    all.add(new Breakpoint(root.resolve(fields[1].strip()), number, condition));
                }
            } catch (InvalidPathException _) {
                // A damaged line: the others still count.
            }
        }
        return new Breakpoints(all, exceptions);
    }

    private static String unescape(String text) {
        var plain = new StringBuilder();
        for (var i = 0; i < text.length(); i++) {
            var c = text.charAt(i);
            if ((c == '\\') && (i + 1 < text.length())) {
                var next = text.charAt(++i);
                plain.append(switch (next) {
                    case 't' -> '\t';
                    case 'n' -> '\n';
                    default -> next;
                });
            } else {
                plain.append(c);
            }
        }
        return plain.toString();
    }
}
