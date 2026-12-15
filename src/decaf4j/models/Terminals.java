package decaf4j.models;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonValue;

/**
 * The terminal tabs a project's window had open when it closed, in order, and the one chosen; kept in the project's
 * {@link ProjectFolder} as {@code terminals.json}, so that opening the project again opens them again, unless the user
 * turned that off:
 *
 * <pre>
 * {
 *   "version": 1,
 *   "selected": 1,
 *   "shown": true,
 *   "tabs": [
 *     {"name": "Local", "folder": "/home/me/work/shop/src", "running": "mvn -q test", "history": "..."},
 *     {"name": "login", "agent": true, "editor": true, "folder": "/home/me/work/shop-worktrees/login",
 *      "running": "claude --continue", "history": "..."}
 *   ]
 * }
 * </pre>
 *
 * {@code shown} says the Terminal tool window was showing, and {@code selected} which of its tabs was chosen, counting
 * only the tool window's. A tab is a shell, or one running the agent of the worktree in {@code folder}
 * ({@link Worktrees}), named after the worktree; {@code editor} says it was among the editor's tabs rather than in the
 * tool window. {@code folder} is where a shell was; {@code running} the
 * command line of the program the shell was running, if any, or for an agent's tab the command that runs the agent
 * again where it left off; {@code history} the lines it showed, with the control sequences that draw them. The programs
 * themselves end with the window; opening the project starts them again. The file is one person's: the
 * {@code .gitignore} decaf4j writes in the folder leaves it out of version control.
 */
public value record Terminals(int selected, boolean shown, List<Tab> tabs) {

    public static final int VERSION = 1;

    public static final String FILE_NAME = "terminals.json";

    public static final Terminals EMPTY = new Terminals(0, false, List.of());

    /**
     * A tab: its name, whether it runs a worktree's agent, whether it was among the editor's tabs, the folder it was in
     * (the agent's worktree), the program its shell was running ("" for none) or the command that runs its agent again,
     * and its history.
     */
    public value record Tab(String name, boolean agent, boolean editor, Path folder, String running, String history) {

        public Tab {
            folder = folder.toAbsolutePath().normalize();
        }
    }

    public Terminals {
        tabs = List.copyOf(tabs);
        selected = tabs.isEmpty() ? 0 : Math.clamp(selected, 0, tabs.size() - 1);
    }

    public static Path location(Path project) {
        return ProjectFolder.file(project, FILE_NAME);
    }

    /**
     * The tabs a project had open, or none when it has no such file or the file cannot be read.
     */
    public static Terminals load(Path project) {
        var file = location(project);
        if (!Files.isRegularFile(file)) {
            return EMPTY;
        }
        try {
            return fromJson(JsonData.read(file));
        } catch (IOException | RuntimeException _) {
            return EMPTY;
        }
    }

    /**
     * Keeps the tabs in the project's {@code .decaf4j} folder; with no tabs, removes the file instead.
     */
    public void save(Path project) throws IOException {
        if (tabs.isEmpty()) {
            forget(project);
            return;
        }
        ProjectFolder.create(project);
        JsonData.write(location(project), toJson());
    }

    /**
     * Removes the file, so that opening the project again opens no terminals.
     */
    public static void forget(Path project) throws IOException {
        Files.deleteIfExists(location(project));
    }

    public JsonObject toJson() {
        var items = new ArrayList<JsonValue>();
        for (var tab : tabs) {
            var each = new LinkedHashMap<String, JsonValue>();
            each.put("name", JsonData.text(tab.name()));
            each.put("agent", tab.agent() ? JsonBoolean.of(true) : null);
            each.put("editor", tab.editor() ? JsonBoolean.of(true) : null);
            each.put("folder", JsonData.text(tab.folder().toString()));
            each.put("running", JsonData.text(tab.running()));
            each.put("history", JsonData.text(tab.history()));
            items.add(JsonData.object(each));
        }
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("version", JsonNumber.of(VERSION));
        json.put("selected", JsonNumber.of(selected));
        json.put("shown", JsonBoolean.of(shown));
        json.put("tabs", JsonArray.of(items));
        return JsonData.object(json);
    }

    /**
     * What a file holds; a tab without a folder, or whose folder is not a path, is left out.
     */
    public static Terminals fromJson(JsonValue json) {
        var tabs = new ArrayList<Tab>();
        for (var item : JsonData.list(json, "tabs")) {
            var folder = JsonData.string(item, "folder", "");
            if (folder.isBlank()) {
                continue;
            }
            try {
                tabs.add(new Tab(
                    JsonData.string(item, "name", ""),
                    JsonData.bool(item, "agent", false),
                    JsonData.bool(item, "editor", false),
                    Path.of(folder),
                    JsonData.string(item, "running", ""),
                    JsonData.string(item, "history", "")
                ));
            } catch (InvalidPathException _) {
                // Left out, as a tab without a folder is.
            }
        }
        return new Terminals(JsonData.integer(json, "selected", 0), JsonData.bool(json, "shown", false), tabs);
    }
}
