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
import jdk.incubator.json.JsonValue;

/**
 * What decaf4j knows of a repository's git worktrees beyond what git does: the branch each started from, which it is
 * compared with and merged back into, and the agent that runs in it; and the agent command last chosen. Kept in the
 * {@link ProjectFolder} of the repository's main worktree as {@code worktrees.json}, so every window of the repository
 * reads the same file:
 *
 * <pre>
 * {
 *   "version": 1,
 *   "command": "claude",
 *   "worktrees": [
 *     {
 *       "folder": "/home/me/work/shop-worktrees/login-form",
 *       "base": "main",
 *       "command": "claude",
 *       "resume": "claude --continue"
 *     }
 *   ]
 * }
 * </pre>
 *
 * The worktrees themselves are git's, listed by {@code git worktree list}, made by decaf4j or not; a worktree missing
 * here simply has nothing recorded. The file is one person's: the {@code .gitignore} decaf4j writes in the folder
 * leaves it out of version control. An earlier decaf4j kept agents in {@code agents.json}; that file is read when this
 * one is missing and removed when this one is written.
 */
public value record Worktrees(String command, List<Entry> worktrees) {

    public static final int VERSION = 1;

    public static final String FILE_NAME = "worktrees.json";

    /**
     * The file an earlier decaf4j kept its agents in, each a worktree with its branch, base and commands.
     */
    public static final String EARLIER_FILE_NAME = "agents.json";

    public static final Worktrees EMPTY = new Worktrees("", List.of());

    /**
     * A worktree's folder, the branch it started from ("" when not known), the agent command that runs in it ("" for
     * none), and the one that runs the agent again where it left off ("" to run {@code command} again).
     */
    public value record Entry(Path folder, String base, String command, String resume) {

        public Entry {
            folder = folder.toAbsolutePath().normalize();
            base = (base == null) ? "" : base;
            command = (command == null) ? "" : command;
            resume = (resume == null) ? "" : resume;
        }

        /**
         * The command that starts the agent again after it has run: its resume command, else its command.
         */
        public String again() {
            return resume.isBlank() ? command : resume;
        }

        public Entry withBase(String newBase) {
            return new Entry(folder, newBase, command, resume);
        }

        public Entry withAgent(String newCommand, String newResume) {
            return new Entry(folder, base, newCommand, newResume);
        }
    }

    public Worktrees {
        command = (command == null) ? "" : command;
        worktrees = List.copyOf(worktrees);
    }

    public static Path location(Path repository) {
        return ProjectFolder.file(repository, FILE_NAME);
    }

    /**
     * What a repository keeps, from {@code worktrees.json} in its main worktree, else from an earlier decaf4j's
     * {@code agents.json}; nothing when neither is there or can be read.
     */
    public static Worktrees load(Path repository) {
        var file = location(repository);
        var earlier = ProjectFolder.file(repository, EARLIER_FILE_NAME);
        var found = Files.isRegularFile(file) ? file : earlier;
        if (!Files.isRegularFile(found)) {
            return EMPTY;
        }
        try {
            return fromJson(JsonData.read(found));
        } catch (IOException | RuntimeException _) {
            return EMPTY;
        }
    }

    /**
     * Writes the file, and removes an earlier decaf4j's {@code agents.json}, which it replaces.
     */
    public void save(Path repository) throws IOException {
        ProjectFolder.create(repository);
        JsonData.write(location(repository), toJson(), Set.of("command", "worktrees"));
        Files.deleteIfExists(ProjectFolder.file(repository, EARLIER_FILE_NAME));
    }

    /**
     * What is recorded for the worktree in {@code folder}, or null.
     */
    public Entry entry(Path folder) {
        var key = folder.toAbsolutePath().normalize();
        return worktrees.stream().filter(each -> each.folder().equals(key)).findFirst().orElse(null);
    }

    /**
     * These and {@code entry}, which replaces one for the same folder; its command, when it has one, becomes the
     * command last chosen.
     */
    public Worktrees with(Entry entry) {
        var list = new ArrayList<Entry>();
        for (var each : worktrees) {
            if (!each.folder().equals(entry.folder())) {
                list.add(each);
            }
        }
        list.add(entry);
        return new Worktrees(entry.command().isBlank() ? command : entry.command(), list);
    }

    /**
     * These without what is recorded for {@code folder}.
     */
    public Worktrees without(Path folder) {
        var key = folder.toAbsolutePath().normalize();
        return new Worktrees(command, worktrees.stream().filter(each -> !each.folder().equals(key)).toList());
    }

    public JsonObject toJson() {
        var items = new ArrayList<JsonValue>();
        for (var entry : worktrees) {
            var each = new LinkedHashMap<String, JsonValue>();
            each.put("folder", JsonData.text(entry.folder().toString()));
            each.put("base", JsonData.text(entry.base()));
            each.put("command", JsonData.text(entry.command()));
            each.put("resume", JsonData.text(entry.resume()));
            items.add(JsonData.object(each));
        }
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("version", JsonNumber.of(VERSION));
        json.put("command", JsonData.text(command));
        json.put("worktrees", JsonArray.of(items));
        return JsonData.object(json);
    }

    /**
     * What a file holds, or an earlier decaf4j's {@code agents.json}; an entry without a folder is left out.
     */
    public static Worktrees fromJson(JsonValue json) {
        var entries = new ArrayList<Entry>();
        var items = new ArrayList<JsonValue>(JsonData.list(json, "worktrees"));
        items.addAll(JsonData.list(json, "agents"));
        for (var item : items) {
            var folder = JsonData.string(item, "folder", "");
            if (folder.isBlank()) {
                continue;
            }
            try {
                entries.add(new Entry(
                    Path.of(folder),
                    JsonData.string(item, "base", ""),
                    JsonData.string(item, "command", ""),
                    JsonData.string(item, "resume", "")
                ));
            } catch (InvalidPathException _) {
                // Left out, as an entry without a folder is.
            }
        }
        return new Worktrees(JsonData.string(json, "command", ""), entries);
    }
}
