package decaf4j.views;

import com.formdev.flatlaf.extras.FlatSVGIcon;
import com.google.common.io.MoreFiles;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import javax.swing.Icon;

/**
 * decaf4j's own icons, for buttons and trees: SVGs that {@code assets/icons/generate.py} draws into
 * {@code resources/decaf4j/icons}, painted by FlatLaf's SVG icon. Each has a light and a dark version, and FlatLaf takes
 * the one that suits the look in use, changing with it, and greys it out on a button that is disabled. They are 16 pixels
 * at the normal size and grow with the interface font, sharp at any scale.
 *
 * <p>An icon can be shared by any number of components.
 */
final class Icons {

    static final Icon RUN = load("run");
    static final Icon DEBUG = load("debug");
    static final Icon STOP = load("stop");
    static final Icon PAUSE = load("pause");
    static final Icon RESUME = load("resume");
    static final Icon RERUN = load("rerun");
    static final Icon RERUN_FAILED = load("rerunFailed");
    static final Icon RUN_PASSED = load("runPassed");
    static final Icon RUN_FAILED = load("runFailed");
    static final Icon TEST_PASSED = load("testPassed");
    static final Icon TEST_FAILED = load("testFailed");
    static final Icon TEST_SKIPPED = load("testSkipped");
    static final Icon TEST_STOPPED = load("testStopped");
    static final Icon TEST_WAITING = load("testWaiting");
    static final Icon TEST_RUNNING = load("testRunning");
    static final Icon EXPAND_ALL = load("expandAll");
    static final Icon COLLAPSE_ALL = load("collapseAll");
    static final Icon CLOCK = load("clock");
    static final Icon STEP_OVER = load("stepOver");
    static final Icon STEP_INTO = load("stepInto");
    static final Icon STEP_OUT = load("stepOut");

    static final Icon SETTINGS = load("settings");
    static final Icon REFRESH = load("refresh");
    static final Icon CLOSE = load("close");
    static final Icon ADD = load("add");
    static final Icon REMOVE = load("remove");
    static final Icon COPY = load("copy");
    static final Icon UP = load("up");
    static final Icon DOWN = load("down");
    static final Icon POWER = load("power");
    static final Icon CONSOLE = load("console");
    static final Icon TERMINAL = load("terminal");
    static final Icon WORKTREE = load("worktree");
    static final Icon AGENT_IDLE = load("agentIdle");
    static final Icon AGENT_WORKING = load("agentWorking");
    static final Icon AGENT_BLOCKED = load("agentBlocked");
    static final Icon AGENT_DONE = load("agentDone");
    static final Icon AGENT_EXITED = load("agentExited");
    static final Icon AGENT_FAILED = load("agentFailed");
    static final Icon ZOOM_IN = load("zoomIn");
    static final Icon ZOOM_OUT = load("zoomOut");

    static final Icon SEARCH = load("search");
    static final Icon REPLACE = load("replace");
    static final Icon SAVE = load("save");
    static final Icon EXIT = load("exit");
    static final Icon BACK = load("back");
    static final Icon FORWARD = load("forward");
    static final Icon REFORMAT = load("reformat");
    static final Icon INTENTION = load("intention");
    static final Icon QUICK_FIX = load("quickFix");
    static final Icon DIFF = load("diff");
    static final Icon BREAKPOINT = load("breakpoint");

    static final Icon COMMIT = load("commit");
    static final Icon PUSH = load("push");
    static final Icon PULL = load("pull");
    static final Icon FETCH = load("fetch");
    static final Icon BRANCH = load("branch");
    static final Icon MERGE = load("merge");
    static final Icon PULL_REQUEST = load("pullRequest");
    static final Icon HISTORY = load("history");

    static final Icon REVERT = load("revert");
    static final Icon APPLY_RIGHT = load("applyRight");
    static final Icon APPLY_LEFT = load("applyLeft");

    static final Icon FOLDER = load("folder");
    static final Icon PACKAGE = load("package");
    static final Icon LIBRARY = load("library");
    static final Icon LIBRARIES = load("libraries");
    static final Icon CLASS = load("class");
    static final Icon FILE = load("file");
    static final Icon FILE_TEXT = load("fileText");
    static final Icon FILE_JAVA = load("fileJava");
    static final Icon FILE_CODE = load("fileCode");
    static final Icon FILE_JSON = load("fileJson");
    static final Icon FILE_BUILD = load("fileBuild");
    static final Icon FILE_IMAGE = load("fileImage");
    static final Icon FILE_SQL = load("fileSql");
    static final Icon FILE_SHELL = load("fileShell");

    static final Icon DB_CONNECTION = load("dbConnection");
    static final Icon DB_CONNECTED = load("dbConnected");
    static final Icon DB_SCHEMA = load("dbSchema");
    static final Icon DB_TABLE = load("dbTable");
    static final Icon DB_VIEW = load("dbView");
    static final Icon DB_COLUMN = load("dbColumn");
    static final Icon DB_KEY = load("dbKey");
    static final Icon DB_FOREIGN_KEY = load("dbForeignKey");
    static final Icon DB_INDEX = load("dbIndex");
    static final Icon DB_ROUTINE = load("dbRoutine");

    /**
     * The files of the builds decaf4j imports.
     */
    private static final Set<String> BUILD_FILES = Set.of(
        "pom.xml",
        "build.gradle",
        "build.gradle.kts",
        "settings.gradle",
        "settings.gradle.kts",
        "gradle.properties",
        "build.sbt"
    );

    private static final Set<String> TEXT = Set.of(
        "txt",
        "md",
        "properties",
        "yml",
        "yaml",
        "toml",
        "ini",
        "cfg",
        "conf",
        "csv",
        "log",
        "gitignore"
    );

    private static final Set<String> CODE = Set.of(
        "xml",
        "html",
        "htm",
        "css",
        "js",
        "mjs",
        "ts",
        "tsx",
        "jsx",
        "kt",
        "kts",
        "scala",
        "sc",
        "groovy",
        "gradle",
        "py",
        "rb",
        "go",
        "rs",
        "c",
        "h",
        "cpp",
        "hpp",
        "cs",
        "swift",
        "php"
    );

    private static final Set<String> IMAGES = Set.of("png", "jpg", "jpeg", "gif", "svg", "bmp", "ico", "webp");

    private static final Set<String> SCRIPTS = Set.of("sh", "bash", "zsh", "bat", "cmd", "ps1");

    private Icons() {
    }

    /**
     * The icon of a file, by its name: a build file, then by its extension.
     */
    static Icon forFile(Path file) {
        var name = file.getFileName();
        if (name == null) {
            return FILE;
        }
        var lower = name.toString().toLowerCase(Locale.ROOT);
        if (BUILD_FILES.contains(lower)) {
            return FILE_BUILD;
        }
        return switch (MoreFiles.getFileExtension(Path.of(lower))) {
            case "java" -> FILE_JAVA;
            case "json" -> FILE_JSON;
            case "sql" -> FILE_SQL;
            case String text when TEXT.contains(text) -> FILE_TEXT;
            case String code when CODE.contains(code) -> FILE_CODE;
            case String image when IMAGES.contains(image) -> FILE_IMAGE;
            case String script when SCRIPTS.contains(script) -> FILE_SHELL;
            default -> FILE;
        };
    }

    /**
     * The icon a menu shows beside an action, or null for an action that has none.
     */
    static Icon forAction(IdeAction action) {
        return switch (action) {
            case OPEN_FILE, GO_TO_FILE -> FILE;
            case OPEN_FOLDER -> FOLDER;
            case SAVE -> SAVE;
            case CLOSE_TAB, HIDE_TOOL_WINDOW -> CLOSE;
            case TERMINAL_PANEL, TERMINAL_NEW_TAB -> TERMINAL;
            case WORKTREES_PANEL, NEW_WORKTREE, SHOW_WORKTREES -> WORKTREE;
            case AGENT_NEEDING_YOU -> AGENT_BLOCKED;
            case TERMINAL_COPY -> COPY;
            case SETTINGS, PROJECT_SETTINGS, EDIT_CONFIGURATIONS -> SETTINGS;
            case EXIT -> EXIT;
            case FIND, FIND_IN_FILES, SEARCH_EVERYWHERE -> SEARCH;
            case REPLACE, REPLACE_IN_FILES -> REPLACE;
            case FIND_NEXT, NEXT_RESULT -> DOWN;
            case FIND_PREVIOUS, PREVIOUS_RESULT -> UP;
            case GO_TO_CLASS -> CLASS;
            case BACK -> BACK;
            case FORWARD -> FORWARD;
            case REFORMAT_CODE -> REFORMAT;
            case SHOW_CONTEXT_ACTIONS -> INTENTION;
            case COMPARE_WITH_SAVED, COMPARE_WITH_FILE, COMPARE_TWO_FILES, COMPARE_WITH_HEAD, COMPARE_WITH_BRANCH -> DIFF;
            case MERGE_THREE_FILES, RESOLVE_CONFLICTS -> MERGE;
            case COMMIT, DB_COMMIT -> COMMIT;
            case PUSH, FORCE_PUSH -> PUSH;
            case PULL_MERGE, PULL_REBASE -> PULL;
            case FETCH -> FETCH;
            case BRANCHES, NEW_BRANCH -> BRANCH;
            case SHOW_PULL_REQUESTS, CREATE_PULL_REQUEST -> PULL_REQUEST;
            case FILE_HISTORY, SHOW_LOG, DB_HISTORY, LOCAL_HISTORY, RECENT_CHANGES -> HISTORY;
            case IMPORT_BUILD -> FILE_BUILD;
            case RELOAD_BUILD, RELOAD_CLASSES -> REFRESH;
            case RUN, RUN_CURRENT_FILE, DB_EXECUTE -> RUN;
            case DEBUG, DEBUG_CURRENT_FILE, ATTACH_DEBUGGER -> DEBUG;
            case RERUN_TESTS -> RERUN;
            case RERUN_FAILED_TESTS -> RERUN_FAILED;
            case STOP -> STOP;
            case TOGGLE_BREAKPOINT, VIEW_BREAKPOINTS -> BREAKPOINT;
            case RESUME -> RESUME;
            case PAUSE -> PAUSE;
            case STEP_OVER -> STEP_OVER;
            case STEP_INTO -> STEP_INTO;
            case STEP_OUT -> STEP_OUT;
            case DB_ROLLBACK -> REVERT;
            case DB_NEW_CONSOLE -> CONSOLE;
            case DB_CONNECTIONS -> DB_CONNECTION;
            default -> null;
        };
    }

    /**
     * An icon drawn at another size, for a place smaller than a button, such as the buttons on a merge's bands.
     */
    static Icon sized(Icon icon, int size) {
        return ((FlatSVGIcon) icon).derive(size, size);
    }

    /**
     * Whether an icon was found and drawn from its SVG, for tests.
     */
    static boolean found(Icon icon) {
        return (icon instanceof FlatSVGIcon svg) && svg.hasFound();
    }

    private static FlatSVGIcon load(String name) {
        return new FlatSVGIcon("decaf4j/icons/" + name + ".svg", Icons.class.getClassLoader());
    }
}
