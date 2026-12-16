package decaf4j.views;

import decaf4j.git.Branch;
import decaf4j.git.ChangedFile;
import decaf4j.git.GitException;
import decaf4j.git.Repository;
import decaf4j.git.Worktree;
import decaf4j.models.Work;
import decaf4j.models.Worktrees;
import decaf4j.terminal.Activity;
import decaf4j.terminal.History;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.event.HierarchyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.Timer;
import javax.swing.table.DefaultTableCellRenderer;

/**
 * The Worktrees tool window: every git worktree of the repository, as {@code git worktree list} gives them, the main
 * one included, made by decaf4j or by anything else. Each is a folder with a branch of its own, so that several pieces
 * of work, and the coding agents doing them, go on at once without getting in each other's way, or in the user's.
 *
 * <p>New Worktree asks for a name, which is the branch's too, and what to run there: an agent (Claude Code, Codex, any
 * command) or nothing, for a shell. A worktree's row says what its terminals are doing, in every window (the most
 * urgent of them, as their {@link Activity} tells), for how long, and what it has changed since the branch it started
 * from. From here its changes are reviewed in the diff windows, committed, merged into this window's branch (conflicts
 * go to the merge window, as any merge's do) or opened as a pull request; it opens in a window of its own, or is
 * removed with its folder and, if asked, its branch. What git does not know (each worktree's base and agent) is kept in
 * {@link Worktrees}, in the main worktree, shared by the repository's windows.
 */
final class WorktreesPanel extends JPanel {

    /**
     * How often the rows' states are drawn again.
     */
    private static final int STATE_MS = 1000;

    /**
     * How often the worktrees are listed and counted again while the panel shows.
     */
    private static final int COUNT_MS = 5000;

    /**
     * A worktree whose status takes longer than this to read has its index refreshed (see {@link Repository#refreshIndex}),
     * so the next status need not read its files again.
     */
    private static final long SLOW_STATUS_NANOS = Duration.ofMillis(250).toNanos();

    /**
     * How long after refreshing a worktree's index it may be refreshed again, when its status is still slow to read: the
     * refresh takes the index's lock, which an agent committing at that moment would find taken, so it is not done at
     * every count of a worktree whose status is slow for other reasons.
     */
    private static final long INDEX_REFRESH_GAP_NANOS = Duration.ofMinutes(2).toNanos();

    /**
     * When each worktree's index was last refreshed, by {@link System#nanoTime}, in every window.
     */
    private static final Map<Path, Long> INDEX_REFRESHED = new ConcurrentHashMap<>();

    /**
     * A worktree as its row shows it: git's view of it, what decaf4j keeps for it (null when nothing), and the branch it
     * is compared with ("" when none: the main worktree, or one whose start is not known and cannot be guessed).
     */
    value record Row(Worktree git, Worktrees.Entry entry, String base) {

        Path folder() {
            return git.path().toAbsolutePath().normalize();
        }

        String name() {
            return folder().getFileName().toString();
        }

        String branch() {
            return git.branch();
        }

        boolean isMain() {
            return git.main();
        }

        String command() {
            return (entry == null) ? "" : entry.command();
        }
    }

    /**
     * What a worktree has done in git: commits on its branch since its base, files changed but not committed; or why
     * they could not be counted ({@code problem}, else null).
     */
    value record Counts(int commits, int uncommitted, String problem) {
    }

    /**
     * What a reading of the repository found: its worktrees, what decaf4j keeps for them, and their counts.
     */
    value record Reading(Path repository, List<Row> rows, Worktrees kept, Map<Path, Counts> counts) {
    }

    /**
     * The first column: the state's icon and words.
     */
    private value record StateCell(Icon icon, String text) {
    }

    private final IdeFrame frame;
    private final GitActions actions;
    private final TerminalPanel terminals;
    private final RowTable<Row> table;
    private final JLabel empty = new JLabel("", SwingConstants.CENTER);
    private final Map<Path, TerminalView> agentTabs = new HashMap<>();
    private final Map<Path, Counts> counts = new HashMap<>();
    private final Timer states = new Timer(STATE_MS, _ -> repaintRows());
    private final Timer counting = new Timer(COUNT_MS, _ -> refreshWhileShowing());
    private final List<Runnable> listeners = new ArrayList<>();
    private Path project;
    private Path repository;
    private Worktrees kept = Worktrees.EMPTY;

    /**
     * Whether the worktrees are counted again by the timer and when the window comes to the front (Worktree counts, a
     * kind of background work).
     */
    private boolean countAutomatically = true;

    /**
     * A panel whose terminals, in this window, are {@code terminals}'s tabs.
     */
    WorktreesPanel(IdeFrame frame, GitActions actions, TerminalPanel terminals) {
        super(new BorderLayout());
        this.frame = frame;
        this.actions = actions;
        this.terminals = terminals;
        table = new RowTable<>(List.of(
            new RowTable.Column<>("State", this::stateCell, 190),
            new RowTable.Column<>("Worktree", WorktreesPanel::title, 0),
            new RowTable.Column<>("Branch", row -> (row.branch() == null) ? "(detached)" : row.branch(), 160),
            new RowTable.Column<>("Base", Row::base, 110),
            new RowTable.Column<>("Changes", this::changesOf, 200),
            new RowTable.Column<>("Agent", Row::command, 110)
        ));
        table.getColumnModel().getColumn(0).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable list,
                                                           Object value,
                                                           boolean selected,
                                                           boolean focused,
                                                           int row,
                                                           int column) {
                super.getTableCellRendererComponent(list, "", selected, focused, row, column);
                if (value instanceof StateCell(var icon, var text)) {
                    setIcon(icon);
                    setText(text);
                }
                return this;
            }
        });
        table.onActivate(this::terminal);
        table.onMenu(this::menu);
        var bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        bar.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        var add = DiffFrame.button("New Worktree…", "A folder with a branch of its own, running an agent or a shell", this::newWorktree);
        add.setIcon(Icons.ADD);
        bar.add(add);
        for (var button : List.of(
            selectedButton("Terminal", "Show the worktree's terminal, starting its agent or a shell when it has none", this::terminal),
            selectedButton("Run Agent…", "Run an agent in the worktree, in a terminal tab of its own", this::runAgent),
            selectedButton("Changes", "What changed in the worktree since its base, committed or not", this::showChanges),
            selectedButton("Commit…", "Commit everything changed in the worktree", this::commit),
            selectedButton("Merge…", "Merge the worktree's branch into this window's branch", this::merge),
            selectedButton("Pull Request…", "Push the worktree's branch and open a pull request into its base", this::pullRequest),
            selectedButton("Open in Window", "Open the worktree in a window of its own", this::openWindow),
            selectedButton("Remove…", "End its terminals and delete the worktree's folder", this::remove)
        )) {
            bar.add(button);
        }
        add(bar, BorderLayout.NORTH);
        var scroll = new JScrollPane(table);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        add(scroll, BorderLayout.CENTER);
        empty.setForeground(Theme.hint());
        empty.setText("<html><center>Only the main worktree so far.<br>New Worktree makes a folder with a branch of its own,"
            + " and runs an agent such as <code>claude</code> there, or a shell.</center></html>");
        add(empty, BorderLayout.SOUTH);
        // Hidden, the panel lists the worktrees without counting them, as nothing shows the counts; shown, it counts them.
        addHierarchyListener(event -> {
            if (((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) && isShowing()) {
                refresh();
            }
        });
        states.start();
    }

    private static String title(Row row) {
        if (row.isMain()) {
            return row.name() + " (main)";
        }
        return row.git().prunable() ? row.name() + " (folder missing)" : row.name();
    }

    private void refreshWhileShowing() {
        if (countAutomatically && isShowing()) {
            refresh();
        }
    }

    /**
     * Counts the worktrees again by the timer and when the window comes to the front, or stops doing so; off, they are
     * counted only when the panel is shown and after its commands.
     */
    void countAutomatically(boolean on) {
        countAutomatically = on;
    }

    /**
     * The window came to the front, after worktrees may have been made, removed or changed elsewhere: lists them again,
     * and counts them while the panel shows, unless counting by itself is off.
     */
    void windowActivated() {
        refresh(null, countAutomatically && isShowing());
    }

    private void repaintRows() {
        if (isShowing()) {
            table.repaint();
        }
    }

    private JButton selectedButton(String text, String tooltip, Consumer<Row> action) {
        return DiffFrame.button(text, tooltip, () -> withSelected(action));
    }

    private void withSelected(Consumer<Row> action) {
        var row = table.selected();
        if (row == null) {
            frame.showMessage("Choose a worktree first");
            return;
        }
        action.accept(row);
    }

    /**
     * Lists the worktrees of the project's repository; the terminals of the project before belong to it no more.
     */
    void open(Path root) {
        project = (root == null) ? null : root.toAbsolutePath().normalize();
        repository = project;
        kept = Worktrees.EMPTY;
        agentTabs.clear();
        counts.clear();
        table.setRows(List.of());
        empty.setVisible(false);
        refresh();
    }

    /**
     * Calls {@code listener} each time the worktrees have been read again.
     */
    void onRows(Runnable listener) {
        listeners.add(listener);
    }

    /**
     * The worktrees as last read, the main one first.
     */
    List<Row> rows() {
        return table.rows();
    }

    /**
     * The row of the worktree in {@code folder}, or null.
     */
    Row rowOf(Path folder) {
        var key = folder.toAbsolutePath().normalize();
        return table.rows().stream().filter(row -> row.folder().equals(key)).findFirst().orElse(null);
    }

    /**
     * The folder of the repository's main worktree, where {@link Worktrees} are kept; the project's until read.
     */
    Path repository() {
        return repository;
    }

    @Override
    public void addNotify() {
        super.addNotify();
        counting.start();
    }

    @Override
    public void removeNotify() {
        counting.stop();
        super.removeNotify();
    }

    /**
     * Lists the worktrees again, off the event dispatch thread, and counts their changes while the panel shows; hidden,
     * the counts are left as they were, to be read again when it is shown.
     */
    void refresh() {
        refresh(null);
    }

    private void refresh(Path select) {
        refresh(select, isShowing());
    }

    private void refresh(Path select, boolean counting) {
        if ((project == null) || (actions.controller().repository() == null)) {
            return;
        }
        var work = counting ? Work.WORKTREE_COUNTS : Work.GIT;
        actions.controller().read(this, work, repo -> read(repo, counting), reading -> {
            repository = reading.repository();
            kept = reading.kept();
            if (counting) {
                counts.clear();
                counts.putAll(reading.counts());
            }
            var chosen = (select != null) ? select : selectedFolder();
            table.setRows(reading.rows());
            empty.setVisible(reading.rows().size() <= 1);
            var index = indexOf(chosen);
            if (index >= 0) {
                table.setRowSelectionInterval(index, index);
            }
            for (var listener : listeners) {
                listener.run();
            }
        });
    }

    private Path selectedFolder() {
        var row = table.selected();
        return (row == null) ? null : row.folder();
    }

    private int indexOf(Path folder) {
        var rows = table.rows();
        for (var i = 0; i < rows.size(); i++) {
            if (rows.get(i).folder().equals(folder)) {
                return i;
            }
        }
        return rows.isEmpty() ? -1 : 0;
    }

    /**
     * Reads a repository's worktrees, what decaf4j keeps for them and their counts, off the event dispatch thread.
     */
    static Reading read(Repository repo) throws GitException {
        return read(repo, true);
    }

    /**
     * Reads a repository's worktrees and what decaf4j keeps for them, with their counts only when {@code counting}
     * (else none), off the event dispatch thread.
     */
    private static Reading read(Repository repo, boolean counting) throws GitException {
        var listed = repo.worktrees().stream().filter(each -> !each.bare()).toList();
        if (listed.isEmpty()) {
            return new Reading(repo.workTree(), List.of(), Worktrees.EMPTY, Map.of());
        }
        var main = listed.getFirst();
        var root = main.path().toAbsolutePath().normalize();
        var kept = Worktrees.load(root);
        var rows = new ArrayList<Row>();
        var found = new HashMap<Path, Counts>();
        for (var each : listed) {
            var entry = kept.entry(each.path());
            var row = new Row(each, entry, baseOf(each, entry, main));
            rows.add(row);
            if (counting) {
                found.put(row.folder(), countOf(repo, row));
            }
        }
        return new Reading(root, rows, kept, found);
    }

    /**
     * The branch a worktree is compared with: the one it was started from, when decaf4j knows it; else the main
     * worktree's branch; none for the main worktree itself.
     */
    private static String baseOf(Worktree worktree, Worktrees.Entry entry, Worktree main) {
        if ((entry != null) && !entry.base().isBlank()) {
            return entry.base();
        }
        if (worktree.main() || (main.branch() == null) || main.branch().equals(worktree.branch())) {
            return "";
        }
        return main.branch();
    }

    private static Counts countOf(Repository repo, Row row) {
        if (!Files.isDirectory(row.folder())) {
            return new Counts(0, 0, "Folder missing");
        }
        try {
            var worktree = repo.at(row.folder());
            var commits = row.base().isBlank() ? 0 : worktree.commitsBetween(row.base(), "HEAD");
            var started = System.nanoTime();
            var uncommitted = worktree.status(false).files().size();
            if ((System.nanoTime() - started > SLOW_STATUS_NANOS) && mayRefreshIndex(row.folder())) {
                worktree.refreshIndex();
            }
            return new Counts(commits, uncommitted, null);
        } catch (GitException | RuntimeException e) {
            return new Counts(0, 0, e.getMessage());
        }
    }

    /**
     * Whether the index of the worktree in {@code folder} may be refreshed now, noting that it is when it may.
     */
    private static boolean mayRefreshIndex(Path folder) {
        var now = System.nanoTime();
        var last = INDEX_REFRESHED.get(folder);
        if ((last != null) && (now - last < INDEX_REFRESH_GAP_NANOS)) {
            return false;
        }
        INDEX_REFRESHED.put(folder, now);
        return true;
    }

    /**
     * Changes what is kept for the repository's worktrees, read again first, as another window may have changed it.
     */
    private void keep(UnaryOperator<Worktrees> change) {
        if (repository == null) {
            return;
        }
        kept = change.apply(Worktrees.load(repository));
        try {
            kept.save(repository);
        } catch (IOException e) {
            actions.error("Worktrees", "Cannot keep what decaf4j knows of the worktrees: " + e.getMessage());
        }
    }

    /**
     * Forgets what is kept for the worktree in {@code folder}, which is gone, and lists the worktrees again.
     */
    void forget(Path folder) {
        agentTabs.remove(folder.toAbsolutePath().normalize());
        keep(all -> all.without(folder));
        refresh();
    }

    private Worktrees.Entry entryOf(Row row) {
        var entry = kept.entry(row.folder());
        return (entry != null) ? entry : new Worktrees.Entry(row.folder(), row.base(), "", "");
    }

    // What the rows show.

    /**
     * The terminals, in every window, that belong to a worktree: those started in its folder or under it, but not in a
     * worktree nested in it.
     */
    List<TerminalView> terminalsOf(Row row) {
        var found = new ArrayList<TerminalView>();
        for (var view : IdeFrame.terminalsEverywhere()) {
            var owner = owner(view.folder());
            if ((owner != null) && owner.folder().equals(row.folder())) {
                found.add(view);
            }
        }
        return found;
    }

    /**
     * The worktree a folder is in: the one whose folder holds it most closely; null when none does.
     */
    Row owner(Path folder) {
        var where = folder.toAbsolutePath().normalize();
        Row best = null;
        for (var row : table.rows()) {
            if (where.startsWith(row.folder()) && ((best == null) || (row.folder().getNameCount() > best.folder().getNameCount()))) {
                best = row;
            }
        }
        return best;
    }

    /**
     * Of a worktree's terminals, the one most in need of the user: waiting for them, then working, then finished, then
     * idle, then ended; null when it has none.
     */
    TerminalView mostUrgent(Row row) {
        TerminalView best = null;
        for (var view : terminalsOf(row)) {
            if ((best == null) || (urgency(view.state()) > urgency(best.state()))) {
                best = view;
            }
        }
        return best;
    }

    private static int urgency(Activity.State state) {
        return switch (state) {
            case BLOCKED -> 5;
            case WORKING -> 4;
            case DONE -> 3;
            case IDLE -> 2;
            case EXITED -> 1;
        };
    }

    private StateCell stateCell(Row row) {
        var view = mostUrgent(row);
        if (view == null) {
            return row.command().isBlank() ? new StateCell(null, "") : new StateCell(Icons.AGENT_IDLE, "Not running");
        }
        var state = view.state();
        var since = Duration.ofMillis(System.currentTimeMillis() - view.activity().since());
        var words = TerminalPanel.describe(view, state);
        var colon = words.indexOf(':');
        var text = ((colon < 0) ? words : words.substring(0, colon)) + " · " + age(since);
        var others = terminalsOf(row).size();
        if (others > 1) {
            text += " · " + GitActions.count(others, "terminal");
        }
        return new StateCell(TerminalPanel.iconOf(state, view.activity().exitCode()), text);
    }

    static String age(Duration duration) {
        if (duration.toMinutes() < 1) {
            return duration.toSeconds() + "s";
        }
        if (duration.toHours() < 1) {
            return duration.toMinutes() + "m";
        }
        return duration.toHours() + "h " + duration.toMinutesPart() + "m";
    }

    /**
     * What a worktree has changed, as its row says: commits since its base and files not committed.
     */
    String changesOf(Row row) {
        return changesText(counts.get(row.folder()));
    }

    /**
     * Counts in words: commits since the base and files not committed, or why they could not be counted.
     */
    static String changesText(Counts found) {
        if (found == null) {
            return "";
        }
        if (found.problem() != null) {
            return found.problem();
        }
        if ((found.commits() == 0) && (found.uncommitted() == 0)) {
            return "No changes";
        }
        var parts = new StringBuilder();
        if (found.commits() > 0) {
            parts.append(GitActions.count(found.commits(), "commit"));
        }
        if (found.uncommitted() > 0) {
            if (!parts.isEmpty()) {
                parts.append(", ");
            }
            parts.append(GitActions.count(found.uncommitted(), "file")).append(" not committed");
        }
        return parts.toString();
    }

    private JPopupMenu menu() {
        var menu = new JPopupMenu();
        var row = table.selected();
        if (row != null) {
            menu.add(item("Show Terminal", () -> terminal(row)));
            menu.add(item("New Terminal", () -> newTerminal(row)));
            menu.add(item("Run Agent…", () -> runAgent(row)));
            menu.addSeparator();
            menu.add(item("Show Changes", () -> showChanges(row)));
            menu.add(item("Commit…", () -> commit(row)));
            menu.add(item("Merge into This Window's Branch…", () -> merge(row)));
            menu.add(item("Create Pull Request…", () -> pullRequest(row)));
            menu.add(item("Set Base…", () -> setBase(row)));
            menu.addSeparator();
            menu.add(item("Open in Window", () -> openWindow(row)));
            menu.add(item("Remove…", () -> remove(row)));
            menu.addSeparator();
        }
        menu.add(item("New Worktree…", this::newWorktree));
        menu.add(item("Prune Missing Worktrees", this::prune));
        return menu;
    }

    private static JMenuItem item(String text, Runnable action) {
        var item = new JMenuItem(text);
        item.addActionListener(_ -> action.run());
        return item;
    }

    // Making one.

    /**
     * Asks for a new worktree, and makes it.
     */
    void newWorktree() {
        newWorktree(null, null);
    }

    /**
     * Asks for a new worktree, named {@code name} (a branch to check out, or a new one) and starting from
     * {@code start} when they are given, and makes it.
     */
    void newWorktree(String name, String start) {
        if ((project == null) || (actions.controller().repository() == null)) {
            frame.noRepository();
            return;
        }
        var status = actions.controller().status();
        var current = ((status == null) || (status.branch() == null)) ? "HEAD" : status.branch();
        actions.controller().read(repo -> repo.branches(), branches -> {
            var local = new ArrayList<String>();
            var checkedOut = new HashMap<String, Path>();
            for (var branch : branches) {
                if (!branch.isRemote()) {
                    local.add(branch.name());
                    if (branch.worktree() != null) {
                        checkedOut.put(branch.name(), Path.of(branch.worktree()));
                    }
                }
            }
            var form = new NewWorktreeForm(repository, current, local, checkedOut, kept.command(), name, start);
            if (ask(form)) {
                create(form.request());
            }
        });
    }

    /**
     * Shows New Worktree, with Create enabled only while the form is fine; whether Create was chosen.
     */
    private boolean ask(NewWorktreeForm form) {
        var create = new JButton("Create");
        var cancel = new JButton("Cancel");
        var pane = new JOptionPane(
            form.component(),
            JOptionPane.PLAIN_MESSAGE,
            JOptionPane.DEFAULT_OPTION,
            null,
            new Object[] {create, cancel},
            create
        );
        create.addActionListener(_ -> pane.setValue(create));
        cancel.addActionListener(_ -> pane.setValue(cancel));
        form.onValidity(create::setEnabled);
        var dialog = pane.createDialog(frame, "New Worktree");
        dialog.getRootPane().setDefaultButton(create);
        dialog.addWindowFocusListener(new WindowAdapter() {
            @Override
            public void windowGainedFocus(WindowEvent event) {
                form.nameField().requestFocusInWindow();
            }
        });
        dialog.setVisible(true);
        dialog.dispose();
        return pane.getValue() == create;
    }

    /**
     * Adds the worktree {@code request} asks for, keeps its base and agent, and starts its agent there, or a shell.
     */
    void create(NewWorktreeForm.Request request) {
        var folder = request.folder();
        actions.controller().run("Add worktree " + request.name(), repo -> {
            try {
                Files.createDirectories(folder.getParent());
            } catch (IOException e) {
                throw new GitException("Cannot create " + folder.getParent() + ": " + e.getMessage(), null);
            }
            repo.addWorktree(folder, request.name(), !request.existing(), request.existing() ? null : request.from());
            return null;
        }, _ -> {
            if (request.command().isBlank()) {
                adopt(request, false);
                show(terminals.newShell(request.name(), folder));
            } else {
                adopt(request, true);
            }
        });
    }

    /**
     * Takes in a worktree that {@code request} made: keeps its base and agent, starts its agent (showing its tab only
     * if {@code show}) when it has one, and lists it; the agent's tab, or null.
     */
    TerminalView adopt(NewWorktreeForm.Request request, boolean show) {
        var folder = request.folder();
        var base = request.existing() ? baseForExisting() : request.from();
        keep(all -> all.with(new Worktrees.Entry(folder, base, request.command(), request.resume())));
        var view = request.command().isBlank() ? null : startAgent(folder, request.command(), "", show);
        refresh(folder);
        return view;
    }

    /**
     * Runs {@code command} as the agent of the worktree in {@code folder}, resumed with {@code resume}, keeping it as
     * the worktree's agent, in a tab of its own shown only if {@code show}; the tab, or null when it cannot start.
     */
    TerminalView runAgent(Path folder, String command, String resume, boolean show) {
        var key = folder.toAbsolutePath().normalize();
        var row = rowOf(key);
        var entry = (row != null) ? entryOf(row) : new Worktrees.Entry(key, "", "", "");
        keep(all -> all.with(entry.withAgent(command, resume)));
        var view = startAgent(key, command, "", show);
        table.repaint();
        return view;
    }

    private String baseForExisting() {
        var main = rows().isEmpty() ? null : rows().getFirst().branch();
        return (main == null) ? "" : main;
    }

    // Terminals.

    private void show(TerminalView view) {
        if (view != null) {
            IdeFrame.reveal(view);
        }
    }

    /**
     * Shows the worktree's terminal most in need of the user, in whichever window it is; one whose agent ended starts
     * again where it left off, under the lines it showed; with none, starts the worktree's agent again, or a shell.
     */
    void terminal(Row row) {
        if (!Files.isDirectory(row.folder())) {
            actions.error("Terminal", "The worktree's folder " + row.folder() + " is gone. Prune it, or remove it.");
            return;
        }
        var view = mostUrgent(row);
        var entry = kept.entry(row.folder());
        var agent = agentTabs.get(row.folder());
        if ((view != null) && (view == agent) && view.session().isEnded() && (entry != null) && !entry.again().isBlank()) {
            startAgent(row.folder(), entry.again(), History.of(view.terminal(), TerminalView.SCROLLBACK), true);
            return;
        }
        if (view != null) {
            show(view);
            return;
        }
        if ((entry != null) && !entry.again().isBlank()) {
            startAgent(row.folder(), entry.again(), "", true);
            return;
        }
        newTerminal(row);
    }

    private void newTerminal(Row row) {
        if (!Files.isDirectory(row.folder())) {
            actions.error("Terminal", "The worktree's folder " + row.folder() + " is gone.");
            return;
        }
        show(terminals.newShell(row.name(), row.folder()));
    }

    /**
     * Asks for an agent command and runs it in the worktree, in a tab of its own; it is kept as the worktree's agent.
     */
    private void runAgent(Row row) {
        if (!Files.isDirectory(row.folder())) {
            actions.error("Run Agent", "The worktree's folder " + row.folder() + " is gone.");
            return;
        }
        var entry = entryOf(row);
        var commands = new ArrayList<>(NewWorktreeForm.COMMANDS);
        var last = entry.command().isBlank() ? kept.command() : entry.command();
        if (!last.isBlank() && !commands.contains(last)) {
            commands.addFirst(last);
        }
        var command = new JComboBox<>(commands.toArray(String[]::new));
        command.setEditable(true);
        command.setSelectedItem(last.isBlank() ? commands.getFirst() : last);
        var resume = new JTextField(entry.command().equals(last) ? entry.resume() : resumeFor(last), 28);
        command.addActionListener(_ -> resume.setText(resumeFor(String.valueOf(command.getSelectedItem()))));
        var form = GitActions.form(
            new GitActions.Row("In:", new JLabel(row.folder().toString())),
            new GitActions.Row("Run:", command),
            new GitActions.Row("Resume with:", resume)
        );
        if (!actions.ask("Run Agent", form, command)) {
            return;
        }
        var line = String.valueOf(command.getSelectedItem()).strip();
        if (line.isEmpty()) {
            return;
        }
        runAgent(row.folder(), line, resume.getText().strip(), true);
    }

    /**
     * What to suggest for resuming an agent run by {@code command}: Claude Code's and Codex's own ways of going on with
     * the last conversation in the folder, which is the worktree; nothing for another program, which is then started
     * again as it was.
     */
    static String resumeFor(String command) {
        var line = command.strip();
        var program = line.split("\\s+", 2)[0];
        return switch (program) {
            case "claude" -> line + " --continue";
            case "codex" -> "codex resume --last";
            default -> "";
        };
    }

    /**
     * Runs {@code command}, a worktree's agent, in its folder, in a new tab under {@code history}, in place of this
     * window's tab of that agent and where that tab was, else where Settings › Terminal puts agents, and shows the tab
     * if {@code show}; null when it cannot start.
     */
    private TerminalView startAgent(Path folder, String command, String history, boolean show) {
        var old = agentTabs.get(folder);
        var editor = ((old != null) && terminals.contains(old)) ? terminals.isInEditor(old) : TerminalPanel.agentsInEditor();
        return startAgent(folder, command, history, show, editor);
    }

    /**
     * Runs a worktree's agent as {@link #startAgent(Path, String, String, boolean)} does, among the editor's tabs if
     * {@code editor}, else in the Terminal tool window.
     */
    private TerminalView startAgent(Path folder, String command, String history, boolean show, boolean editor) {
        var old = agentTabs.remove(folder);
        if ((old != null) && terminals.contains(old)) {
            terminals.close(old);
        }
        try {
            var view = terminals.startAgent(folder.getFileName().toString(), command, folder, history, show, editor);
            agentTabs.put(folder, view);
            if (show) {
                show(view);
            }
            return view;
        } catch (IOException | RuntimeException e) {
            actions.error("Run Agent", "Cannot start " + command + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * This window's tab running the agent of the worktree in {@code folder}, or null.
     */
    TerminalView agentTabOf(Path folder) {
        var view = agentTabs.get(folder.toAbsolutePath().normalize());
        return ((view != null) && terminals.contains(view)) ? view : null;
    }

    /**
     * The command that runs an agent's tab's agent again where it left off, for keeping the tab: the worktree's resume
     * command, else its command; "" when the tab is not an agent's.
     */
    String againFor(TerminalView view) {
        for (var each : agentTabs.entrySet()) {
            if (each.getValue() == view) {
                var entry = kept.entry(each.getKey());
                return (entry == null) ? "" : entry.again();
            }
        }
        return "";
    }

    /**
     * Opens again an agent's tab that was open when decaf4j last closed, running {@code command} in the worktree in
     * {@code folder} under the lines the tab showed, among the editor's tabs if it was there; null when the folder is
     * gone.
     */
    TerminalView restore(Path folder, String command, String history, boolean editor) {
        if (!Files.isDirectory(folder) || command.isBlank()) {
            return null;
        }
        return startAgent(folder.toAbsolutePath().normalize(), command, history, false, editor);
    }

    // Reviewing and bringing back.

    /**
     * What a worktree is to read: the repository there, where its branch left its base, and what changed since.
     */
    value record Review(Repository worktree, String mergeBase, List<ChangedFile> files) {
    }

    /**
     * Reads what changed in a worktree since its branch left its base, committed or not, and hands it to {@code done}.
     */
    void review(Row row, Consumer<Review> done) {
        actions.controller().read(repo -> {
            var worktree = repo.at(row.folder());
            var from = row.base().isBlank() ? "HEAD" : worktree.mergeBase(row.base(), "HEAD");
            return new Review(worktree, from, worktree.changesSince(from));
        }, done);
    }

    private void showChanges(Row row) {
        var since = row.base().isBlank() ? "its last commit" : row.base();
        review(row, review -> {
            if (review.files().isEmpty()) {
                frame.showMessage(row.name() + " has no changes since " + since);
                return;
            }
            new ChangesWindow(
                row.name() + ": changes since " + since,
                (files, file, from, to, fromLabel, toLabel) -> {
                    actions.showFileDiff(review.worktree(), files, file, from, to, fromLabel, toLabel);
                },
                review.files(),
                review.mergeBase(),
                null,
                row.base().isBlank() ? "HEAD" : row.base(),
                row.name()
            ).setVisible(true);
        });
    }

    private void commit(Row row) {
        var message = new JTextArea(6, 50);
        message.setLineWrap(true);
        var working = isWorking(row) ? "<br>Its agent is still working: what it writes from now on is left out." : "";
        var on = (row.branch() == null) ? "" : " on " + row.branch();
        var form = GitActions.form(
            new GitActions.Row("", new JLabel("<html>Commit every change in " + row.folder() + on + "." + working)),
            new GitActions.Row("", new JScrollPane(message))
        );
        if (!actions.ask("Commit Worktree's Changes", form, message) || message.getText().isBlank()) {
            return;
        }
        commitAll(row, message.getText().strip());
    }

    /**
     * Commits every change in a worktree, with {@code message}.
     */
    void commitAll(Row row, String message) {
        actions.controller().run("Commit in " + row.name(), repo -> {
            var worktree = repo.at(row.folder());
            worktree.stageAll();
            return worktree.commit(message, false);
        }, _ -> refresh());
    }

    private boolean isWorking(Row row) {
        var view = mostUrgent(row);
        return (view != null) && (view.state() == Activity.State.WORKING);
    }

    private void merge(Row row) {
        if (row.branch() == null) {
            actions.error("Merge", row.name() + " is on no branch (detached): there is nothing to merge.");
            return;
        }
        if (row.folder().equals(project)) {
            actions.error("Merge", "This window is on " + row.branch() + ". Merge it from the window of the worktree to merge it into.");
            return;
        }
        var found = counts.get(row.folder());
        if ((found != null) && (found.uncommitted() > 0)) {
            var choice = JOptionPane.showOptionDialog(
                frame,
                row.name() + " has " + GitActions.count(found.uncommitted(), "file") + " not committed, which a merge leaves out.",
                "Merge Worktree",
                JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE,
                null,
                new Object[] {"Commit First…", "Merge Commits Only", "Cancel"},
                "Commit First…"
            );
            if (choice == 0) {
                commit(row);
                return;
            }
            if (choice != 1) {
                return;
            }
        }
        actions.merge(row.branch());
    }

    private void pullRequest(Row row) {
        if (row.branch() == null) {
            actions.error("Create Pull Request", row.name() + " is on no branch (detached).");
            return;
        }
        actions.controller().read(repo -> repo.message(row.branch()), last -> {
            var subjectEnd = last.indexOf('\n');
            var title = new JTextField((subjectEnd < 0) ? last : last.substring(0, subjectEnd), 40);
            var body = new JTextArea((subjectEnd < 0) ? "" : last.substring(subjectEnd).strip(), 8, 40);
            body.setLineWrap(true);
            var into = new JTextField(row.base(), 20);
            var draft = new JCheckBox("Draft");
            var form = GitActions.form(
                new GitActions.Row("From:", new JLabel(row.branch())),
                new GitActions.Row("Into:", into),
                new GitActions.Row("Title:", title),
                new GitActions.Row("Description:", new JScrollPane(body)),
                new GitActions.Row("", draft)
            );
            if (!actions.ask("Create Pull Request", form, title) || title.getText().isBlank()) {
                return;
            }
            var github = actions.controller().github();
            var heading = title.getText().strip();
            var description = body.getText();
            var base = into.getText().strip();
            var isDraft = draft.isSelected();
            actions.controller().run(
                "Create pull request from " + row.branch(),
                repo -> github.create(repo.at(row.folder()), heading, description, base, isDraft),
                url -> {
                    if (actions.confirm("Pull Request", "Created " + url + "\n\nOpen it in the browser?")) {
                        actions.browse(url);
                    }
                }
            );
        });
    }

    /**
     * Asks for the branch a worktree is compared with, merged into and opens pull requests into, and keeps it.
     */
    private void setBase(Row row) {
        actions.controller().read(repo -> repo.branches().stream().filter(each -> !each.isRemote()).map(Branch::name).toList(), local -> {
            var base = new JComboBox<>(local.toArray(String[]::new));
            base.setEditable(true);
            base.setSelectedItem(row.base());
            var form = GitActions.form(new GitActions.Row("Base of " + row.name() + ":", base));
            if (!actions.ask("Set Base", form, base)) {
                return;
            }
            var chosen = String.valueOf(base.getSelectedItem()).strip();
            keep(all -> all.with(entryOf(row).withBase(chosen)));
            refresh();
        });
    }

    private void openWindow(Row row) {
        if (!Files.isDirectory(row.folder())) {
            actions.error("Open in Window", "The worktree's folder " + row.folder() + " is gone.");
            return;
        }
        IdeFrame.openWindow(row.folder());
    }

    private void prune() {
        actions.controller().run("Prune worktrees", repo -> {
            repo.pruneWorktrees();
            return null;
        }, _ -> refresh());
    }

    /**
     * Ends a worktree's terminals and deletes its folder, and its branch if asked; one whose folder is gone is only
     * forgotten.
     */
    private void remove(Row row) {
        if (row.isMain()) {
            actions.error("Remove Worktree", "The main worktree holds the repository and cannot be removed.");
            return;
        }
        if (!Files.isDirectory(row.folder())) {
            IdeFrame.closeTerminalsUnder(row.folder());
            agentTabs.remove(row.folder());
            keep(all -> all.without(row.folder()));
            prune();
            return;
        }
        var found = counts.get(row.folder());
        var dirty = (found != null) && (found.uncommitted() > 0);
        var deleteBranch = new JCheckBox("Delete the branch " + row.branch() + " too, with commits not merged anywhere");
        deleteBranch.setVisible(row.branch() != null);
        var discard = new JCheckBox("Discard its changes not committed", false);
        discard.setVisible(dirty);
        var running = terminalsOf(row).size();
        var ending = (running == 0) ? "" : " Its " + GitActions.count(running, "terminal") + " end.";
        var form = GitActions.form(
            new GitActions.Row("", new JLabel("<html>Delete the worktree " + row.folder() + "?" + ending)),
            new GitActions.Row("", deleteBranch),
            new GitActions.Row("", discard)
        );
        if (!actions.ask("Remove Worktree", form, null)) {
            return;
        }
        if (dirty && !discard.isSelected()) {
            actions.error("Remove Worktree", "The worktree has changes not committed: commit them, or choose to discard them.");
            return;
        }
        removeWorktree(row, discard.isSelected(), deleteBranch.isSelected());
    }

    /**
     * Ends a worktree's terminals and closes its windows, removes it ({@code force}: with changes not committed) and its
     * branch if {@code alsoBranch}, and forgets it.
     */
    void removeWorktree(Row row, boolean force, boolean alsoBranch) {
        IdeFrame.closeTerminalsUnder(row.folder());
        agentTabs.remove(row.folder());
        IdeFrame.closeWindowsUnder(row.folder());
        actions.controller().run("Remove worktree " + row.name(), repo -> {
            repo.removeWorktree(row.folder(), force);
            if (alsoBranch && (row.branch() != null)) {
                repo.deleteBranch(row.branch(), true);
            }
            return null;
        }, _ -> {
            keep(all -> all.without(row.folder()));
            refresh();
        });
    }
}
