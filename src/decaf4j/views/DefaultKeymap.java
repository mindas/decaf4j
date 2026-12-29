package decaf4j.views;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * IntelliJ IDEA's default keymaps. decaf4j's actions have by default the keys of the IntelliJ IDEA actions that do the
 * same, in the keymap IntelliJ IDEA itself takes by default on the system decaf4j runs on: macOS on a Mac, GNOME or KDE
 * on those Linux desktops, XWin on any other Unix desktop, and Windows elsewhere. So people who know IntelliJ IDEA find
 * the keys they know.
 *
 * <p>As in IntelliJ IDEA, each keymap is another with some actions' keys changed: Windows is the keys {@link IdeAction}
 * gives, XWin changes some (keys an X window manager takes for itself), GNOME and KDE change XWin's, and macOS changes
 * Windows', with Ctrl and Cmd swapped in the keys it takes from Windows unchanged. The changes are copied from IntelliJ
 * IDEA's keymap files ({@code platform/platform-resources/src/keymaps} in intellij-community) for the actions decaf4j
 * has; add an action's changes here when it is added to {@link IdeAction}.
 *
 * <p>The system property {@code decaf4j.keymap} names a keymap to take instead, as {@code gnome}; the tests take Windows.
 */
enum DefaultKeymap {

    WINDOWS("Windows", null, Map.of()),

    XWIN("XWin", WINDOWS, Map.ofEntries(
        change(IdeAction.RUN_TO_CURSOR, "alt shift 9"),
        change(IdeAction.ATTACH_DEBUGGER, "ctrl alt 5"),
        change(IdeAction.SURROUND_WITH, "ctrl alt shift B", "ctrl alt T"),
        change(IdeAction.TERMINAL_COPY, "ctrl shift C", "ctrl C", "ctrl INSERT"),
        change(IdeAction.TERMINAL_PASTE, "ctrl shift V", "ctrl V", "shift INSERT")
    )),

    GNOME("GNOME", XWIN, Map.ofEntries(
        change(IdeAction.BACK, "alt shift LEFT"),
        change(IdeAction.FORWARD, "alt shift RIGHT"),
        change(IdeAction.EVALUATE, "alt shift 8"),
        change(IdeAction.FIND, "ctrl F", "alt shift 3"),
        change(IdeAction.FIND_USAGES, "alt shift 7"),
        change(IdeAction.MOVE_LINE_UP),
        change(IdeAction.MOVE_LINE_DOWN),
        change(IdeAction.NEXT_RESULT, "alt shift DOWN"),
        change(IdeAction.PREVIOUS_RESULT, "alt shift UP")
    )),

    KDE("KDE", XWIN, Map.ofEntries(
        change(IdeAction.CLOSE_TAB, "ctrl 4"),
        change(IdeAction.TERMINAL_CLOSE_TAB, "ctrl 4"),
        change(IdeAction.CHANGE_SIGNATURE, "ctrl 6"),
        change(IdeAction.EVALUATE, "alt shift 8"),
        change(IdeAction.EXTRACT_VARIABLE, "alt shift V"),
        change(IdeAction.FIND, "ctrl F", "alt shift 3"),
        change(IdeAction.FIND_USAGES, "alt shift 7"),
        change(IdeAction.REFORMAT_CODE, "alt shift L"),
        change(IdeAction.STOP, "ctrl 2"),
        change(IdeAction.RELOAD_CLASSES, "ctrl 9"),
        change(IdeAction.TOGGLE_BREAKPOINT, "ctrl 8"),
        change(IdeAction.VIEW_BREAKPOINTS, "ctrl shift 8")
    )),

    MACOS("macOS", WINDOWS, Map.ofEntries(
        change(IdeAction.CLOSE_TAB, "meta W"),
        change(IdeAction.TERMINAL_CLOSE_TAB, "meta W"),
        change(IdeAction.SETTINGS, "meta COMMA"),
        change(IdeAction.PROJECT_SETTINGS, "meta SEMICOLON"),
        change(IdeAction.EXIT, "meta Q"),
        change(IdeAction.FIND, "meta F"),
        change(IdeAction.FIND_NEXT, "meta G"),
        change(IdeAction.FIND_PREVIOUS, "meta shift G"),
        change(IdeAction.SEARCH_PANEL, "meta 3"),
        change(IdeAction.GO_TO_CLASS, "meta O"),
        change(IdeAction.GO_TO_FILE, "meta shift O"),
        change(IdeAction.RELOAD_BUILD, "meta shift I"),
        change(IdeAction.GO_TO_LINE, "meta L"),
        change(IdeAction.BACK, "meta OPEN_BRACKET", "meta alt LEFT"),
        change(IdeAction.FORWARD, "meta CLOSE_BRACKET", "meta alt RIGHT"),
        change(IdeAction.GENERATE, "meta N", "ctrl ENTER"),
        change(IdeAction.OVERRIDE_METHODS, "ctrl O"),
        change(IdeAction.IMPLEMENT_METHODS, "ctrl I"),
        change(IdeAction.OPTIMIZE_IMPORTS, "ctrl alt O"),
        change(IdeAction.BRANCHES),
        change(IdeAction.GIT_PANEL, "meta 9"),
        change(IdeAction.RUN, "ctrl R"),
        change(IdeAction.RUN_CURRENT_FILE, "ctrl shift R"),
        change(IdeAction.DEBUG, "ctrl D"),
        change(IdeAction.DEBUG_CURRENT_FILE, "ctrl shift D"),
        change(IdeAction.ATTACH_DEBUGGER, "alt shift F5"),
        change(IdeAction.RERUN_TESTS, "ctrl meta R", "alt shift R"),
        change(IdeAction.RUN_PANEL, "meta 4"),
        change(IdeAction.PROJECT_PANEL, "meta 1"),
        change(IdeAction.RESUME, "meta alt R", "F9"),
        change(IdeAction.LEFT, "LEFT", "ctrl B"),
        change(IdeAction.RIGHT, "RIGHT", "ctrl F"),
        change(IdeAction.WORD_LEFT, "alt LEFT", "ctrl alt B"),
        change(IdeAction.WORD_LEFT_SELECTING, "alt shift LEFT", "ctrl alt shift B"),
        change(IdeAction.WORD_RIGHT, "alt RIGHT", "ctrl alt F"),
        change(IdeAction.WORD_RIGHT_SELECTING, "alt shift RIGHT", "ctrl alt shift F"),
        change(IdeAction.UP, "UP", "ctrl P"),
        change(IdeAction.DOWN, "DOWN", "ctrl N"),
        change(IdeAction.LINE_START, "meta LEFT", "ctrl A", "HOME"),
        change(IdeAction.LINE_START_SELECTING, "meta shift LEFT", "shift HOME"),
        change(IdeAction.LINE_END, "meta RIGHT", "ctrl E", "END"),
        change(IdeAction.LINE_END_SELECTING, "meta shift RIGHT", "shift END"),
        change(IdeAction.UNDO, "meta Z"),
        change(IdeAction.START_NEW_LINE, "shift ENTER"),
        change(IdeAction.DELETE_LINE, "meta BACK_SPACE"),
        change(IdeAction.JOIN_LINES, "ctrl shift J"),
        change(IdeAction.EXTEND_SELECTION, "alt UP"),
        change(IdeAction.SHRINK_SELECTION, "alt DOWN"),
        change(IdeAction.SELECT_NEXT_OCCURRENCE, "ctrl G"),
        change(IdeAction.UNSELECT_OCCURRENCE, "ctrl shift G"),
        change(IdeAction.SELECT_ALL_OCCURRENCES, "ctrl meta G"),
        change(IdeAction.MATCHING_BRACKET, "ctrl M"),
        change(IdeAction.COMPLETE, "ctrl SPACE"),
        change(IdeAction.QUICK_DOCUMENTATION, "F1", "ctrl J"),
        change(IdeAction.SHOW_CONTEXT_MENU),
        change(IdeAction.TERMINAL_SELECT_ALL, "meta A"),
        change(IdeAction.WORKTREES_PANEL, "meta alt shift A"),
        change(IdeAction.AGENT_NEEDING_YOU, "meta alt shift W"),
        change(IdeAction.TERMINAL_CLEAR, "meta K"),
        change(IdeAction.TERMINAL_NEW_TAB, "meta T"),
        change(IdeAction.ACCEPT_LEFT, "ctrl meta RIGHT"),
        change(IdeAction.ACCEPT_RIGHT, "ctrl meta LEFT")
    ));

    /**
     * The keymap in use, chosen once, when first needed.
     */
    private static final LazyConstant<DefaultKeymap> CURRENT = LazyConstant.of(DefaultKeymap::choose);

    private final String label;
    private final DefaultKeymap parent;
    private final Map<IdeAction, List<String>> changes;

    DefaultKeymap(String label, DefaultKeymap parent, Map<IdeAction, List<String>> changes) {
        this.label = label;
        this.parent = parent;
        this.changes = changes;
    }

    /**
     * The keymap IntelliJ IDEA takes by default on this system, unless the system property {@code decaf4j.keymap}
     * names another.
     */
    static DefaultKeymap current() {
        return CURRENT.get();
    }

    /**
     * Its name, as IntelliJ IDEA shows it.
     */
    String label() {
        return label;
    }

    /**
     * An action's keys in this keymap, written as {@code KeyStroke.getKeyStroke(String)} reads them.
     */
    List<String> keys(IdeAction action) {
        var changed = changes.get(action);
        if (changed != null) {
            return changed;
        }
        if (parent == null) {
            return action.defaults();
        }
        var inherited = parent.keys(action);
        return (this == MACOS) ? inherited.stream().map(DefaultKeymap::swapControlAndCommand).toList() : inherited;
    }

    /**
     * The keymap named, by its constant's name or its label, ignoring case; null when there is none.
     */
    static DefaultKeymap named(String name) {
        for (var keymap : values()) {
            if (keymap.name().equalsIgnoreCase(name) || keymap.label.equalsIgnoreCase(name)) {
                return keymap;
            }
        }
        return null;
    }

    /**
     * The keymap IntelliJ IDEA takes for an operating system and, on Unix, the desktop {@code XDG_CURRENT_DESKTOP}
     * names (such as {@code ubuntu:GNOME}).
     */
    static DefaultKeymap forSystem(String osName, String desktop) {
        var os = osName.toLowerCase(Locale.ROOT);
        if (os.startsWith("mac")) {
            return MACOS;
        }
        if (os.startsWith("windows")) {
            return WINDOWS;
        }
        for (var each : ((desktop == null) ? "" : desktop).split(":")) {
            var name = each.strip().toUpperCase(Locale.ROOT);
            if (name.contains("GNOME")) {
                return GNOME;
            }
            if (name.equals("KDE")) {
                return KDE;
            }
        }
        return XWIN;
    }

    private static DefaultKeymap choose() {
        var named = named(System.getProperty("decaf4j.keymap", ""));
        if (named != null) {
            return named;
        }
        return forSystem(System.getProperty("os.name", ""), System.getenv("XDG_CURRENT_DESKTOP"));
    }

    /**
     * A key with Ctrl and Cmd swapped, as IntelliJ IDEA's macOS keymap takes the keys of the Windows one.
     */
    private static String swapControlAndCommand(String key) {
        var words = new ArrayList<String>();
        for (var word : key.split(" ")) {
            words.add(switch (word) {
                case "ctrl" -> "meta";
                case "meta" -> "ctrl";
                default -> word;
            });
        }
        return String.join(" ", words);
    }

    private static Map.Entry<IdeAction, List<String>> change(IdeAction action, String... keys) {
        return Map.entry(action, List.of(keys));
    }
}
