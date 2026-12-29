package decaf4j.models;

import java.util.Arrays;
import java.util.List;

/**
 * The kinds of work decaf4j does that the Activity Monitor counts CPU for. Those with a description run on their own,
 * not because the user asked, and can be turned off, in the IDE's settings and for a project ({@link IdeSettings},
 * {@link ProjectSettings}); the description says what the work is for, and so what is missing while it is off. The
 * others run because the user asked for them, or are the user's own programs.
 */
public enum Work {

    INDEXING("indexing", "Indexing", null),
    JAVA_ANALYSIS(
        "javaAnalysis",
        "Java analysis",
        "Checks the file in the editor for errors, warnings and inspections as you type. Off, a file is checked only when"
            + " a navigation needs it."
    ),
    JAVA_SIGNATURES(
        "javaSignatures",
        "Java signatures",
        "Keeps the signatures of the project's classes, so javac reads them rather than every source a file needs. Off,"
            + " nothing is prepared after changes, and checking a file reads more sources."
    ),
    IMPLEMENTATION_MARKERS(
        "implementationMarkers",
        "Implementation markers",
        "Finds what extends, implements and overrides the types and methods of the file in the editor, for the gutter's"
            + " arrows down to them. Off, the gutter shows only what they implement or override."
    ),
    CODE_INSIGHT("codeInsight", "Completion, usages and refactoring", null),
    GIT_STATUS(
        "gitStatus",
        "Git status",
        "Reads the git status again whenever the repository changes, for the file colours and the Changes view. Off, it"
            + " is read when a file is saved and after git commands."
    ),
    WORKTREE_COUNTS(
        "worktreeCounts",
        "Worktree counts",
        "Counts each worktree's commits and changed files again every few seconds while the Worktrees tool window shows,"
            + " and when the window comes to the front. Off, they are counted when the tool window opens and after its"
            + " commands."
    ),
    GIT("git", "Git commands", null),
    BUILD_IMPORT(
        "buildImport",
        "Build import",
        "Imports the Maven, Gradle or sbt build again when its files change. Off, it is imported only by Build › Reload."
    ),
    LOCAL_HISTORY(
        "localHistory",
        "Local history",
        "Keeps what the project's files were before they changed, in the editor or by any other program, to compare with and"
            + " to put back. Off, nothing is kept."
    ),
    SEARCH("search", "Find in Files", null),
    RUNS("runs", "Runs and debugging", null),
    PROFILING("profiling", "Profiler", null),
    TERMINALS("terminals", "Terminals", null);

    private final String key;
    private final String label;
    private final String description;

    Work(String key, String label, String description) {
        this.key = key;
        this.label = label;
        this.description = description;
    }

    /**
     * The work's name in the settings files and in the counts of CPU.
     */
    public String key() {
        return key;
    }

    public String label() {
        return label;
    }

    /**
     * What the work is for, and what is missing while it is off; null for work that cannot be turned off.
     */
    public String description() {
        return description;
    }

    public boolean switchable() {
        return description != null;
    }

    /**
     * The work that can be turned off, in the order the settings list it.
     */
    public static List<Work> switchables() {
        return Arrays.stream(values()).filter(Work::switchable).toList();
    }

    /**
     * The work a key names, or null when it names none.
     */
    public static Work byKey(String key) {
        for (var work : values()) {
            if (work.key.equals(key)) {
                return work;
            }
        }
        return null;
    }
}
