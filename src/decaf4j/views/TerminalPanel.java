package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import decaf4j.mcp.McpServer;
import decaf4j.models.IdeSettings;
import decaf4j.models.Terminals;
import decaf4j.process.CpuUse;
import decaf4j.process.Processes;
import decaf4j.terminal.Activity;
import decaf4j.terminal.History;
import decaf4j.terminal.Pty;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * The Terminal tool window at the bottom of the main window: a tab per shell, as IntelliJ IDEA's has, each started in
 * the project's folder, and a button for another. A tab is named by what its program calls the window, and closes when
 * its shell ends; closing a tab hangs up its shell, after asking when a program other than the shell runs in it. When
 * the last tab closes, the tool window hides.
 *
 * <p>A terminal may be moved among the editor's tabs instead ({@link EditorArea}), as IntelliJ IDEA's Move to Editor
 * does, and back; agents' terminals start there unless Settings › Terminal says otherwise. The panel still holds every
 * terminal of its window, wherever it shows: {@link #views()} lists them all.
 *
 * <p>A tab's icon says what its program is doing ({@link Activity}): working, waiting for the user, finished, or, for
 * an agent's tab, which stays open when its program ends, ended. The tabs that wait for the user where they cannot see
 * them are told to the {@link Listener}, which points the user to them.
 */
final class TerminalPanel extends JPanel {

    /**
     * Hears what the panel's terminals do.
     */
    interface Listener {

        /**
         * The last tab has closed.
         */
        void allClosed();

        /**
         * The terminals that wait for the user, or finished, where the user cannot see them, have changed; {@code more}
         * says that one was added, rather than only some gone.
         */
        void waitingChanged(List<TerminalView> waiting, boolean more);

        /**
         * Shows a terminal where it is, with the keyboard: the tool window with its tab, or its editor tab.
         */
        void show(TerminalView view);
    }

    /**
     * The editor's tabs, where the window puts the terminals moved there.
     */
    interface EditorArea {

        /**
         * Adds a tab for a terminal's component, choosing it if {@code select}.
         */
        void add(Component component, String title, Icon icon, boolean select);

        void remove(Component component);

        /**
         * Chooses a terminal's tab.
         */
        void select(Component component);

        void update(Component component, String title, Icon icon, String tooltip);

        /**
         * Whether the user can see a terminal's tab: it is chosen, on screen, in the active window.
         */
        boolean isSeen(Component component);
    }

    /**
     * Answers the question asked before a tab with a program running in it is closed; tests answer in place of the
     * user.
     */
    static Predicate<String> closeAnswers;

    /**
     * How often the tabs' states are looked at again.
     */
    private static final int STATE_MS = 500;

    private static final DateTimeFormatter NOTE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final JTabbedPane tabs = new JTabbedPane();
    private final JLabel message = new JLabel("", SwingConstants.CENTER);
    private final Supplier<Path> folder;
    private final Listener listener;
    private final TerminalView.Host host;

    /**
     * Whom the terminals' programs work for, in the Activity Monitor: the window's project, renamed when it opens.
     */
    private final CpuUse.Owner cpu = new CpuUse.Owner("");
    private final Map<Component, TerminalView> views = new HashMap<>();
    private final Set<TerminalView> kept = new HashSet<>();
    private final Map<TerminalView, Icon> icons = new HashMap<>();
    private final Map<TerminalView, String> tooltips = new HashMap<>();

    /**
     * The terminals among the editor's tabs, in the order they went there.
     */
    private final Set<TerminalView> inEditor = new LinkedHashSet<>();
    private EditorArea editorArea;
    private final Timer states = new Timer(STATE_MS, _ -> updateStates());
    private List<TerminalView> waiting = List.of();
    private JPopupMenu tabMenu;

    /**
     * A panel whose shells start in the folder {@code folder} gives (the user's home when it gives none).
     */
    TerminalPanel(Supplier<Path> folder, Listener listener) {
        super(new BorderLayout());
        this.folder = folder;
        this.listener = listener;
        host = new TerminalView.Host() {

            @Override
            public void titleChanged(TerminalView view) {
                var index = tabs.indexOfComponent(view.component());
                if (index >= 0) {
                    tabs.setTitleAt(index, tabTitle(view));
                } else if (inEditor.contains(view)) {
                    editorArea.update(view.component(), tabTitle(view), icons.get(view), tooltips.get(view));
                }
            }

            @Override
            public void ended(TerminalView view, int exitCode) {
                if (kept.contains(view)) {
                    titleChanged(view);
                    updateStates();
                } else {
                    remove(view);
                }
            }

            @Override
            public void newTab() {
                TerminalPanel.this.newTab();
            }

            @Override
            public void closeTab(TerminalView view) {
                closeAsked(view);
            }

            @Override
            public void moveTab(TerminalView view) {
                move(view);
            }

            @Override
            public boolean isInEditor(TerminalView view) {
                return TerminalPanel.this.isInEditor(view);
            }

            @Override
            public CpuUse.Owner cpuOwner() {
                return cpu;
            }
        };
        tabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_CLOSABLE, true);
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_CLOSE_CALLBACK, (IntConsumer) this::closeTabAsked);
        tabs.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                tabMenu(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                tabMenu(event);
            }
        });
        var add = new JButton(Icons.ADD);
        add.setFocusable(false);
        add.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
        Keymap.tooltip(add, IdeAction.TERMINAL_NEW_TAB, "New Tab", "");
        add.addActionListener(_ -> newTab());
        // The trailing component takes the strip's free width; the button stays at its start, after the last tab.
        var trailing = new JPanel(new BorderLayout());
        trailing.setOpaque(false);
        trailing.add(add, BorderLayout.WEST);
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TRAILING_COMPONENT, trailing);
        tabs.addChangeListener(_ -> updateStates());
        message.setForeground(Theme.hint());
        message.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        add(tabs, BorderLayout.CENTER);
    }

    /**
     * The number of tabs in the tool window, not counting the terminals among the editor's tabs.
     */
    int tabCount() {
        return tabs.getTabCount();
    }

    /**
     * Whom the terminals' programs work for, in the Activity Monitor; the window renames it after its project.
     */
    CpuUse.Owner cpuOwner() {
        return cpu;
    }

    /**
     * Lets the panel put terminals among the window's editor tabs.
     */
    void setEditorArea(EditorArea area) {
        editorArea = area;
    }

    /**
     * Whether a terminal is among the editor's tabs rather than in the tool window.
     */
    boolean isInEditor(TerminalView view) {
        return inEditor.contains(view);
    }

    /**
     * The terminal whose component this is, wherever it shows; null when it is none of the panel's.
     */
    TerminalView viewOf(Component component) {
        return views.get(component);
    }

    /**
     * Whether agents' terminals start among the editor's tabs, as Settings › Terminal says.
     */
    static boolean agentsInEditor() {
        try {
            return IdeSettings.load().agentsInEditor();
        } catch (IOException | RuntimeException _) {
            return IdeSettings.DEFAULT.agentsInEditor();
        }
    }

    /**
     * Moves a terminal from the tool window to the editor's tabs or back, chosen and shown there with the keyboard;
     * its program goes on running, with what it showed.
     */
    void move(TerminalView view) {
        if (inEditor.contains(view)) {
            moveToPanel(view, true);
        } else {
            moveToEditor(view, true);
        }
        listener.show(view);
    }

    /**
     * Puts a terminal of the tool window among the editor's tabs, choosing it there if {@code select}.
     */
    void moveToEditor(TerminalView view, boolean select) {
        var index = tabs.indexOfComponent(view.component());
        if ((editorArea == null) || (index < 0)) {
            return;
        }
        tabs.removeTabAt(index);
        inEditor.add(view);
        editorArea.add(view.component(), tabTitle(view), icons.get(view), select);
        editorArea.update(view.component(), tabTitle(view), icons.get(view), tooltips.get(view));
        if (tabs.getTabCount() == 0) {
            listener.allClosed();
        }
        updateStates();
    }

    /**
     * Puts a terminal of the editor's tabs back in the tool window, choosing its tab there if {@code select}.
     */
    void moveToPanel(TerminalView view, boolean select) {
        if (!inEditor.remove(view)) {
            return;
        }
        editorArea.remove(view.component());
        if (message.getParent() != null) {
            remove(message);
            add(tabs, BorderLayout.CENTER);
            revalidate();
        }
        tabs.addTab(tabTitle(view), icons.get(view), view.component());
        var index = tabs.indexOfComponent(view.component());
        tabs.setToolTipTextAt(index, tooltips.get(view));
        if (select || (tabs.getTabCount() == 1)) {
            tabs.setSelectedIndex(index);
        }
        updateStates();
    }

    /**
     * A tab's context menu in the tool window: moving it to the editor, and closing it.
     */
    private void tabMenu(MouseEvent event) {
        if (!event.isPopupTrigger()) {
            return;
        }
        var index = tabs.indexAtLocation(event.getX(), event.getY());
        var view = (index < 0) ? null : viewOf(tabs.getComponentAt(index));
        if (view == null) {
            return;
        }
        tabMenu = tabMenu(view);
        tabMenu.show(tabs, event.getX(), event.getY());
    }

    /**
     * The context menu of a terminal's tab, in the tool window or among the editor's tabs.
     */
    JPopupMenu tabMenu(TerminalView view) {
        var menu = new JPopupMenu();
        var move = inEditor.contains(view) ? IdeAction.TERMINAL_MOVE_TO_PANEL : IdeAction.TERMINAL_MOVE_TO_EDITOR;
        var moving = new JMenuItem(move.label());
        moving.setEnabled(editorArea != null);
        moving.addActionListener(_ -> move(view));
        menu.add(moving);
        menu.addSeparator();
        var closing = new JMenuItem(IdeAction.TERMINAL_CLOSE_TAB.label());
        var keys = Keymap.current().keys(IdeAction.TERMINAL_CLOSE_TAB);
        closing.setAccelerator(keys.isEmpty() ? null : keys.getFirst());
        closing.addActionListener(_ -> closeAsked(view));
        menu.add(closing);
        return menu;
    }

    /**
     * The last context menu shown on a tab, for tests.
     */
    JPopupMenu lastTabMenu() {
        return tabMenu;
    }

    /**
     * The terminal of the tab shown, or null when there is none.
     */
    TerminalView selected() {
        var component = tabs.getSelectedComponent();
        return (component == null) ? null : viewOf(component);
    }

    /**
     * Shows the panel's terminal, starting one when it has none, and gives it the keyboard.
     */
    void showTerminal() {
        if (tabs.getTabCount() == 0) {
            newTab();
        }
        var view = selected();
        if (view != null) {
            view.requestFocusInWindow();
        }
    }

    /**
     * Starts a shell in a new tab and selects it.
     */
    void newTab() {
        if (!Pty.isSupported()) {
            showMessage("A terminal is not supported on " + System.getProperty("os.name") + " yet.");
            return;
        }
        var environment = environment();
        try {
            open(new TerminalView(host, "Local", Pty.defaultShell(environment), startFolder(), environment, viewSize(), ""), false);
        } catch (IOException | RuntimeException e) {
            showMessage("Cannot start the terminal: " + e.getMessage());
        }
    }

    /**
     * Starts a shell in {@code folder}, in a new tab named {@code name}, and selects it; null when it cannot start.
     */
    TerminalView newShell(String name, Path folder) {
        if (!Pty.isSupported()) {
            showMessage("A terminal is not supported on " + System.getProperty("os.name") + " yet.");
            return null;
        }
        var environment = environment();
        try {
            var view = new TerminalView(host, name, Pty.defaultShell(environment), folder, environment, viewSize(), "");
            open(view, false);
            return view;
        } catch (IOException | RuntimeException e) {
            showMessage("Cannot start the terminal: " + e.getMessage());
            return null;
        }
    }

    /**
     * Runs an agent's {@code command} in {@code folder}, in a new tab named {@code name} that stays open when the
     * command ends, and selects it. The command goes to the user's shell, as typed at its prompt, so it is found on the
     * PATH the shell's startup files set; {@code history} is shown above its output. Throws when the terminal cannot
     * start.
     */
    TerminalView startAgent(String name, String command, Path folder, String history) throws IOException {
        return startAgent(name, command, folder, history, true, agentsInEditor());
    }

    /**
     * Runs an agent as {@link #startAgent(String, String, Path, String)} does, among the editor's tabs if
     * {@code editor} and else in the tool window, selecting its tab only if {@code select}: one an agent starts through
     * decaf4j's tools leaves the user where they are.
     */
    TerminalView startAgent(String name,
                            String command,
                            Path folder,
                            String history,
                            boolean select,
                            boolean editor) throws IOException {
        if (!Pty.isSupported()) {
            throw new IOException("A terminal is not supported on " + System.getProperty("os.name") + " yet.");
        }
        var environment = environment();
        var shown = history.isEmpty() ? "" : withNote(history, "started again: " + command);
        var view = new TerminalView(host, name, Pty.shellCommand(environment, command), folder, environment, viewSize(), shown);
        open(view, true, select, editor);
        return view;
    }

    /**
     * Opens again a shell tab that was open when decaf4j last closed: a shell in {@code folder} (the project's when it
     * is gone) under the lines the tab showed, with {@code running}, the program its shell was running, typed at the
     * prompt for the user to run again or not. Null when the terminal cannot start.
     */
    TerminalView restoreShell(String name, Path folder, String history, String running) {
        if (!Pty.isSupported()) {
            return null;
        }
        var environment = environment();
        var where = Files.isDirectory(folder) ? folder : startFolder();
        var shown = history.isEmpty() ? "" : withNote(history, "restored");
        try {
            var view = new TerminalView(host, name, Pty.defaultShell(environment), where, environment, viewSize(), shown);
            open(view, false);
            if (!running.isBlank()) {
                view.typeWhenReady(running);
            }
            return view;
        } catch (IOException | RuntimeException e) {
            showMessage("Cannot start the terminal: " + e.getMessage());
            return null;
        }
    }

    /**
     * A tab's history with a faint line under it saying why what follows is new.
     */
    private static String withNote(String history, String note) {
        return history + "\u001b[2m── " + note + " " + LocalDateTime.now().format(NOTE_TIME) + " ──\u001b[0m\r\n";
    }

    /**
     * The tabs as they are now, for opening them again when decaf4j starts again: each one's name, folder, history and
     * the program its shell runs, or for an agent's tab the command that runs the agent again ({@code again} says
     * which), which is selected, and whether the panel shows.
     */
    Terminals snapshot(Function<TerminalView, String> again) {
        var list = new ArrayList<Terminals.Tab>();
        for (var view : views()) {
            var history = History.of(view.terminal(), TerminalView.SCROLLBACK);
            if (kept.contains(view)) {
                // An agent's tab is kept with its worktree, where it starts again.
                list.add(new Terminals.Tab(nameOf(view), true, isInEditor(view), view.folder(), again.apply(view), history));
            } else {
                var running = runningProgram(view);
                list.add(new Terminals.Tab(nameOf(view), false, isInEditor(view), currentFolder(view), running, history));
            }
        }
        return new Terminals(Math.max(0, tabs.getSelectedIndex()), isShowing(), list);
    }

    /**
     * Selects the tab at {@code index}, if there is one.
     */
    void selectIndex(int index) {
        if ((index >= 0) && (index < tabs.getTabCount())) {
            tabs.setSelectedIndex(index);
        }
    }

    /**
     * The folder a terminal's shell is in: where it says it is (OSC 7), else, on Linux, its current folder, else where
     * it started.
     */
    static Path currentFolder(TerminalView view) {
        var said = view.terminal().workingDirectory();
        if (said != null) {
            try {
                var path = Path.of(said);
                if (Files.isDirectory(path)) {
                    return path;
                }
            } catch (InvalidPathException _) {
                // Not a path here; the next way is tried.
            }
        }
        try {
            return Files.readSymbolicLink(Path.of("/proc", Integer.toString(view.session().pid()), "cwd"));
        } catch (IOException | UnsupportedOperationException _) {
            return view.folder();
        }
    }

    /**
     * The command line of the program a terminal's shell runs in its foreground, as it would be typed; "" when the
     * shell waits at its prompt or it cannot be told.
     */
    static String runningProgram(TerminalView view) {
        var group = view.session().foregroundGroup();
        if ((group <= 0) || (group == view.session().pid()) || view.session().isEnded()) {
            return "";
        }
        var cmdline = Path.of("/proc", Integer.toString(group), "cmdline");
        try {
            if (Files.isRegularFile(cmdline)) {
                var parts = new String(Files.readAllBytes(cmdline), StandardCharsets.UTF_8).split("\0");
                var words = new ArrayList<String>();
                for (var part : parts) {
                    words.add(quoted(part));
                }
                return String.join(" ", words).strip();
            }
            var result = Processes.run(
                "ps",
                List.of("ps", "-o", "args=", "-p", Integer.toString(group)),
                null,
                null,
                Duration.ofSeconds(2),
                Map.of(),
                null
            );
            return result.ok() ? result.out().strip() : "";
        } catch (IOException _) {
            return "";
        }
    }

    /**
     * A word as a shell reads it back: as it is when it holds nothing special, else in single quotes.
     */
    static String quoted(String word) {
        if (word.matches("[A-Za-z0-9_./:=@%+,-]+")) {
            return word;
        }
        return "'" + word.replace("'", "'\\''") + "'";
    }

    private Dimension viewSize() {
        return (getWidth() > 0) ? new Dimension(getWidth() - 20, getHeight() - 40) : new Dimension(800, 300);
    }

    private void open(TerminalView view, boolean keep) {
        open(view, keep, true, false);
    }

    private void open(TerminalView view, boolean keep, boolean select, boolean editor) {
        views.put(view.component(), view);
        if (keep) {
            kept.add(view);
        }
        icons.put(view, Icons.TERMINAL);
        if (editor && (editorArea != null)) {
            inEditor.add(view);
            editorArea.add(view.component(), tabTitle(view), Icons.TERMINAL, select);
            if (select) {
                view.requestFocusInWindow();
            }
            states.start();
            return;
        }
        if (message.getParent() != null) {
            remove(message);
            add(tabs, BorderLayout.CENTER);
            revalidate();
        }
        var selected = tabs.getSelectedIndex();
        tabs.addTab(tabTitle(view), Icons.TERMINAL, view.component());
        if (select || (selected < 0)) {
            tabs.setSelectedIndex(tabs.getTabCount() - 1);
            view.requestFocusInWindow();
        }
        states.start();
    }

    /**
     * Selects a terminal's tab, in the tool window or among the editor's tabs, and gives it the keyboard.
     */
    void select(TerminalView view) {
        if (inEditor.contains(view)) {
            editorArea.select(view.component());
            view.requestFocusInWindow();
            return;
        }
        var index = tabs.indexOfComponent(view.component());
        if (index >= 0) {
            tabs.setSelectedIndex(index);
            view.requestFocusInWindow();
        }
    }

    /**
     * Whether a terminal is still one of the panel's tabs.
     */
    boolean contains(TerminalView view) {
        return views.containsValue(view);
    }

    /**
     * Closes a terminal's tab, wherever it is, hanging up its program.
     */
    void close(TerminalView view) {
        var index = tabs.indexOfComponent(view.component());
        if (index >= 0) {
            closeTab(index);
            return;
        }
        if (inEditor.contains(view)) {
            views.remove(view.component());
            editorArea.remove(view.component());
            forget(view);
            view.close();
            updateStates();
        }
    }

    /**
     * Closes a terminal's tab as the user asks to, wherever it is: after asking, when a program other than its shell
     * runs in it (an agent, or what the shell runs), whether to end it.
     */
    void closeAsked(TerminalView view) {
        var busy = view.session().isEnded() ? "" : busyWith(view);
        if (!busy.isEmpty()) {
            var question = busy + " is running in \"" + nameOf(view) + "\". Close the tab and end it?";
            if (!confirm(view, question)) {
                return;
            }
        }
        close(view);
    }

    private void closeTabAsked(int index) {
        var view = viewOf(tabs.getComponentAt(index));
        if (view != null) {
            closeAsked(view);
        }
    }

    /**
     * What runs in a terminal besides its shell, in words: an agent, or the program its shell runs; "" for none.
     */
    private String busyWith(TerminalView view) {
        if (kept.contains(view)) {
            return "An agent";
        }
        var running = runningProgram(view);
        if (running.isEmpty()) {
            return "";
        }
        var program = running.split(" ")[0];
        return program.substring(program.lastIndexOf('/') + 1);
    }

    private boolean confirm(TerminalView view, String question) {
        if (closeAnswers != null) {
            return closeAnswers.test(question);
        }
        var choice = JOptionPane.showOptionDialog(
            SwingUtilities.getWindowAncestor(view.component()),
            question,
            "Close Terminal",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.QUESTION_MESSAGE,
            null,
            new Object[] {"Close", "Cancel"},
            "Cancel"
        );
        return choice == 0;
    }

    /**
     * The terminals that wait for the user, or finished, where the user cannot see them, in the order of their tabs.
     */
    List<TerminalView> waiting() {
        return waiting;
    }

    /**
     * What a terminal is called: an agent's tab by the name it was given (its branch), so agents are told apart whatever
     * their programs call their windows; any other by what its program calls the window.
     */
    String nameOf(TerminalView view) {
        return kept.contains(view) ? view.name() : view.title();
    }

    private String tabTitle(TerminalView view) {
        var code = view.activity().exitCode();
        if (code == null) {
            return nameOf(view);
        }
        return nameOf(view) + ((code == 0) ? " (ended)" : " (exit " + code + ")");
    }

    /**
     * Shows each tab's state in its icon, and tells the listener when the tabs waiting for the user change. The tab
     * the user looks at is seen: one that finished there is no longer waiting.
     */
    private void updateStates() {
        var found = new ArrayList<TerminalView>();
        for (var view : views()) {
            var seen = isSeen(view);
            if (seen) {
                view.activity().seen();
            }
            var state = view.state();
            var icon = iconOf(state, view.activity().exitCode());
            var tooltip = describe(view, state);
            if (!view.title().equals(nameOf(view))) {
                tooltip = view.title() + " — " + tooltip;
            }
            var changed = (icons.get(view) != icon) || !tooltip.equals(tooltips.get(view));
            icons.put(view, icon);
            tooltips.put(view, tooltip);
            var index = tabs.indexOfComponent(view.component());
            if (index >= 0) {
                if (tabs.getIconAt(index) != icon) {
                    tabs.setIconAt(index, icon);
                }
                if (!tooltip.equals(tabs.getToolTipTextAt(index))) {
                    tabs.setToolTipTextAt(index, tooltip);
                }
            } else if (changed && inEditor.contains(view)) {
                editorArea.update(view.component(), tabTitle(view), icon, tooltip);
            }
            if (!seen && ((state == Activity.State.BLOCKED) || (state == Activity.State.DONE))) {
                found.add(view);
            }
        }
        if (!found.equals(waiting)) {
            var more = !waiting.containsAll(found);
            waiting = List.copyOf(found);
            listener.waitingChanged(waiting, more);
        }
        if (views.isEmpty()) {
            states.stop();
        }
    }

    /**
     * Whether the user can see a terminal: its tab is selected in the panel on screen, in the active window.
     */
    private boolean isSeen(TerminalView view) {
        if (inEditor.contains(view)) {
            return editorArea.isSeen(view.component());
        }
        if ((tabs.getSelectedComponent() != view.component()) || !isShowing()) {
            return false;
        }
        var window = SwingUtilities.getWindowAncestor(this);
        return (window != null) && window.isActive();
    }

    static Icon iconOf(Activity.State state, Integer exitCode) {
        return switch (state) {
            case IDLE -> Icons.TERMINAL;
            case WORKING -> Icons.AGENT_WORKING;
            case BLOCKED -> Icons.AGENT_BLOCKED;
            case DONE -> Icons.AGENT_DONE;
            case EXITED -> ((exitCode == null) || (exitCode == 0)) ? Icons.AGENT_EXITED : Icons.AGENT_FAILED;
        };
    }

    /**
     * What a terminal's state is, in words, with what its program last said it needs.
     */
    static String describe(TerminalView view, Activity.State state) {
        var words = switch (state) {
            case IDLE -> "Idle";
            case WORKING -> "Working";
            case BLOCKED -> "Needs you";
            case DONE -> "Finished";
            case EXITED -> "Ended";
        };
        var detail = view.activity().detail();
        return detail.isBlank() ? words : (words + ": " + detail);
    }

    private void showMessage(String text) {
        message.setText(text);
        if (tabs.getTabCount() == 0) {
            remove(tabs);
            add(message, BorderLayout.CENTER);
            revalidate();
            repaint();
        }
    }

    private Path startFolder() {
        var project = folder.get();
        if ((project != null) && Files.isDirectory(project)) {
            return project;
        }
        return Path.of(System.getProperty("user.home"));
    }

    /**
     * The environment a shell starts with: decaf4j's, saying the terminal is an xterm with direct colour, as the
     * programs that look at it expect.
     */
    static Map<String, String> environment() {
        var environment = new HashMap<>(System.getenv());
        environment.put("TERM", "xterm-256color");
        environment.put("COLORTERM", "truecolor");
        environment.put("TERM_PROGRAM", "decaf4j");
        // Which decaf4j and which terminal an agent runs in, for the calls it makes to decaf4j's tools (AgentTools).
        var socket = AgentTools.socket();
        if (socket != null) {
            environment.put(McpServer.SOCKET_VARIABLE, socket.toString());
        } else {
            environment.remove(McpServer.SOCKET_VARIABLE);
        }
        environment.put(McpServer.TERMINAL_VARIABLE, UUID.randomUUID().toString());
        // A size from where decaf4j was started would be wrong; the program asks the terminal instead.
        environment.remove("COLUMNS");
        environment.remove("LINES");
        return environment;
    }

    private void closeTab(int index) {
        var view = views.remove(tabs.getComponentAt(index));
        tabs.removeTabAt(index);
        if (view != null) {
            forget(view);
            view.close();
        }
        afterRemoval();
    }

    private void forget(TerminalView view) {
        kept.remove(view);
        icons.remove(view);
        tooltips.remove(view);
        inEditor.remove(view);
    }

    private void remove(TerminalView view) {
        views.remove(view.component());
        var editor = inEditor.contains(view);
        forget(view);
        if (editor) {
            editorArea.remove(view.component());
            updateStates();
            return;
        }
        var index = tabs.indexOfComponent(view.component());
        if (index >= 0) {
            tabs.removeTabAt(index);
            afterRemoval();
        }
    }

    private void afterRemoval() {
        updateStates();
        if (tabs.getTabCount() == 0) {
            listener.allClosed();
        } else {
            var view = selected();
            if (view != null) {
                view.requestFocusInWindow();
            }
        }
    }

    /**
     * Hangs up every shell, as when the window closes.
     */
    void closeAll() {
        for (var i = tabs.getTabCount() - 1; i >= 0; i--) {
            var view = viewOf(tabs.getComponentAt(i));
            if (view != null) {
                view.close();
            }
        }
        tabs.removeAll();
        for (var view : List.copyOf(inEditor)) {
            view.close();
            editorArea.remove(view.component());
        }
        views.clear();
        kept.clear();
        icons.clear();
        tooltips.clear();
        inEditor.clear();
        states.stop();
    }

    /**
     * Every terminal of the window: the tool window's tabs in order, then those among the editor's tabs.
     */
    List<TerminalView> views() {
        var inOrder = new ArrayList<TerminalView>();
        for (var i = 0; i < tabs.getTabCount(); i++) {
            var view = viewOf(tabs.getComponentAt(i));
            if (view != null) {
                inOrder.add(view);
            }
        }
        inOrder.addAll(inEditor);
        return List.copyOf(inOrder);
    }
}
