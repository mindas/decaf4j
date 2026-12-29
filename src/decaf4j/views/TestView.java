package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import decaf4j.controllers.RunController;
import decaf4j.run.ConsoleLinks;
import decaf4j.testing.TestNode.State;
import decaf4j.testing.TestNode;
import decaf4j.testing.TestResults;
import decaf4j.testing.TestSelector;
import decaf4j.views.ColorScheme.Key;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javax.swing.AbstractAction;
import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JToggleButton;
import javax.swing.JToolBar;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.ToolTipManager;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;

/**
 * The results of a run of tests: a tree of the suites and tests, each with how it stands and the time it took, and beside
 * it what the one selected printed and why it failed, all of the run with the top one selected. When the run ends, its
 * first failure is selected, unless the user has chosen something. A double-click, Enter or F4 goes to a test in the
 * editor, to the line that failed when it did.
 */
final class TestView extends JPanel {

    /**
     * What the view needs from the window.
     */
    interface Actions {

        /**
         * Runs again only the tests of a run that failed.
         */
        void rerunFailed(RunController.Run run);

        /**
         * Runs, or debugs, some of a run's tests.
         */
        void runTests(RunController.Run run, List<TestSelector> selectors, boolean debug);

        /**
         * Shows a test in the editor.
         */
        void showTest(RunController.Run run, TestNode test);
    }

    /**
     * Stack frames of JUnit, of the reflection it calls tests by and of decaf4j's runner, which say nothing of a failure.
     */
    private static final Pattern INTERNAL = Pattern.compile(
        "\\s+at (?:[^\\s(/]*/)*(?:org\\.junit\\.|junit\\.|org\\.opentest4j\\.|decaf4j\\.testrunner\\.|jdk\\.internal\\.reflect\\.|" +
            "sun\\.reflect\\.|java\\.lang\\.reflect\\.|java\\.lang\\.invoke\\.).*"
    );

    /**
     * Frames of the JDK's collections, which are JUnit's when they come right after one of its own.
     */
    private static final Pattern COLLECTIONS = Pattern.compile("\\s+at (?:[^\\s(/]*/)*java\\.util\\..*");

    private static final int REFRESH_MILLIS = 100;

    private final Actions actions;
    private final ConsoleView console;
    private final DefaultMutableTreeNode top = new DefaultMutableTreeNode();
    private final DefaultTreeModel model = new DefaultTreeModel(top);
    private final Tree tree = new Tree(model);
    private final Map<TestNode, DefaultMutableTreeNode> shown = new HashMap<>();
    private final JLabel summary = new JLabel(" ");
    private final JProgressBar progress = new JProgressBar();
    private final JButton rerun;
    private final JButton rerunFailed;
    private final JButton stop;
    private final JButton previousFailure;
    private final JButton nextFailure;
    private final JToggleButton passed = toggle(Icons.TEST_PASSED, "Show passed tests", true);
    private final JToggleButton skipped = toggle(Icons.TEST_SKIPPED, "Show skipped tests", true);
    private final JToggleButton slowest = toggle(Icons.CLOCK, "Slowest first", false);
    private final JToggleButton internal = toggle(Icons.LIBRARY, "Show JUnit's own frames in stack traces", false);

    /**
     * Brings the tree up to date a little after something changed, once for all that changed meanwhile.
     */
    private final Timer refresh = new Timer(REFRESH_MILLIS, _ -> refresh());
    private RunController.Run run;

    /**
     * What the console shows the output of.
     */
    private TestNode selected;

    /**
     * Whether the user chose what is selected, so it is left alone.
     */
    private boolean chosen;
    private boolean selecting;
    private int failuresShown;
    private long startedAt;
    private long tookNanos = -1;

    /**
     * A view in a tab of its own, or, for a run being debugged, inside the debugger, whose buttons rerun and stop it.
     */
    TestView(ConsoleView.Actions runs, Actions actions, boolean inDebugger) {
        super(new BorderLayout());
        this.actions = actions;
        console = new ConsoleView(runs);
        console.withoutButtons();
        refresh.setRepeats(false);
        rerun = button(Icons.RERUN, "Rerun", () -> runs.rerun(run));
        rerunFailed = button(Icons.RERUN_FAILED, "Rerun Failed Tests", () -> actions.rerunFailed(run));
        Keymap.tooltip(rerunFailed, IdeAction.RERUN_FAILED_TESTS, "Rerun Failed Tests", "");
        stop = button(Icons.STOP, null, () -> runs.stop(run));
        Keymap.tooltip(stop, IdeAction.STOP, "Stop", "");
        previousFailure = button(Icons.UP, "Previous Failed Test", () -> stepFailure(-1));
        nextFailure = button(Icons.DOWN, "Next Failed Test", () -> stepFailure(1));
        var tools = new JToolBar();
        tools.setFloatable(false);
        if (!inDebugger) {
            tools.add(rerun);
        }
        tools.add(rerunFailed);
        if (!inDebugger) {
            tools.add(stop);
        }
        tools.addSeparator();
        tools.add(passed);
        tools.add(skipped);
        tools.add(slowest);
        tools.add(internal);
        tools.addSeparator();
        tools.add(button(Icons.EXPAND_ALL, "Expand All", this::expandAll));
        tools.add(button(Icons.COLLAPSE_ALL, "Collapse All", this::collapseAll));
        tools.addSeparator();
        tools.add(previousFailure);
        tools.add(nextFailure);
        tools.addSeparator();
        progress.setPreferredSize(new Dimension(140, 6));
        progress.setMaximumSize(new Dimension(140, 6));
        summary.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 8));
        tools.add(progress);
        tools.add(summary);
        for (var each : List.of(passed, skipped, slowest)) {
            each.addActionListener(_ -> refresh());
        }
        internal.addActionListener(_ -> fillConsole());

        tree.addTreeSelectionListener(_ -> {
            if (selecting) {
                return;
            }
            var node = selectedNode();
            if (node != null) {
                chosen = true;
                show(node);
            }
        });
        tree.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if ((event.getClickCount() == 2) && SwingUtilities.isLeftMouseButton(event)) {
                    var path = tree.getPathForLocation(event.getX(), event.getY());
                    if ((path != null) && (nodeOf(path).className() != null)) {
                        actions.showTest(run, nodeOf(path));
                    }
                }
            }

            @Override
            public void mousePressed(MouseEvent event) {
                menu(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                menu(event);
            }
        });
        var goTo = new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                if (selectedNode() != null) {
                    actions.showTest(run, selectedNode());
                }
            }
        };
        tree.getActionMap().put("show-test", goTo);
        tree.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "show-test");
        tree.getInputMap().put(KeyStroke.getKeyStroke("F4"), "show-test");
        var results = new JScrollPane(tree);
        results.setBorder(BorderFactory.createEmptyBorder());
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, results, console);
        split.setDividerLocation(380);
        split.setBorder(BorderFactory.createEmptyBorder());
        DebugView.withoutF8(split);
        add(tools, BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
        // The colours of the bar and of the tree follow the look.
        Theme.follow(this, this::showProgress);
    }

    /**
     * Shows a new run.
     */
    void attach(RunController.Run newRun) {
        run = newRun;
        chosen = false;
        failuresShown = 0;
        startedAt = System.nanoTime();
        tookNanos = -1;
        shown.clear();
        top.removeAllChildren();
        top.setUserObject(run.tests().root());
        shown.put(run.tests().root(), top);
        model.nodeStructureChanged(top);
        console.attach(run);
        select(run.tests().root());
        stop.setEnabled(true);
        refresh();
    }

    RunController.Run run() {
        return run;
    }

    ConsoleView console() {
        return console;
    }

    /**
     * The run went on, and printed something.
     */
    void tested(List<TestResults.Piece> printed) {
        for (var piece : printed) {
            if (piece.node().isIn(selected)) {
                append(piece);
            }
        }
        if (!refresh.isRunning()) {
            refresh.start();
        }
    }

    /**
     * The run ended.
     */
    void finished() {
        tookNanos = System.nanoTime() - startedAt;
        console.finished();
        stop.setEnabled(false);
        refresh.stop();
        refresh();
        var failures = run.tests().failures();
        if (!chosen && !failures.isEmpty()) {
            select(failures.getFirst());
        }
    }

    /**
     * Shows only what a node, and those in it, printed.
     */
    private void show(TestNode node) {
        if (node != selected) {
            selected = node;
            fillConsole();
        }
    }

    private void fillConsole() {
        console.clear();
        for (var piece : run.tests().pieces()) {
            if (piece.node().isIn(selected)) {
                append(piece);
            }
        }
    }

    private void append(TestResults.Piece piece) {
        switch (piece.kind()) {
            case OUT -> console.append(piece.text(), RunController.Output.OUT);
            case ERROR -> console.append(piece.text(), RunController.Output.ERROR);
            case INPUT -> console.append(piece.text(), RunController.Output.INPUT);
            case NOTE -> console.append(piece.text(), RunController.Output.SYSTEM);
            case FAILURE -> appendFailure(piece);
        }
    }

    private void appendFailure(TestResults.Piece piece) {
        console.startLine();
        console.append(internal.isSelected() ? piece.text() : withoutInternal(piece.text()), RunController.Output.ERROR);
        var failure = piece.node().failure();
        if ((failure != null) && failure.hasDifference() && piece.text().equals(failure.trace())) {
            var difference = new ConsoleLinks.Difference(piece.node().name(), failure.expected(), failure.actual());
            console.appendLink("Show the difference between expected and actual", difference);
        }
        console.append("\n", RunController.Output.ERROR);
    }

    /**
     * A stack trace with each group of JUnit's own frames told in one line.
     */
    static String withoutInternal(String trace) {
        var text = new StringBuilder();
        var hidden = 0;
        for (var line : trace.stripTrailing().lines().toList()) {
            if (INTERNAL.matcher(line).matches() || ((hidden > 0) && COLLECTIONS.matcher(line).matches())) {
                hidden++;
                continue;
            }
            hidden = tellHidden(text, hidden);
            text.append(line).append('\n');
        }
        tellHidden(text, hidden);
        return text.toString();
    }

    private static int tellHidden(StringBuilder text, int hidden) {
        if (hidden > 0) {
            text.append("\t… ").append(hidden).append((hidden == 1) ? " internal frame\n" : " internal frames\n");
        }
        return 0;
    }

    /**
     * Brings the tree and the summary up to date with the results.
     */
    private void refresh() {
        if (run == null) {
            return;
        }
        selecting = true;
        try {
            var before = tree.getSelectionPath();
            sync(top);
            if ((before != null) && (selectedNode() != selected) && shown.containsKey(selected)) {
                tree.setSelectionPath(pathOf(selected));
            }
        } finally {
            selecting = false;
        }
        var failures = run.tests().failures();
        for (var failure : failures.subList(Math.min(failuresShown, failures.size()), failures.size())) {
            if (failure.parent() != null) {
                tree.expandPath(pathOf(failure.parent()));
            }
        }
        failuresShown = failures.size();
        rerunFailed.setEnabled(!run.isRunning() && !failures.isEmpty());
        previousFailure.setEnabled(!failures.isEmpty());
        nextFailure.setEnabled(!failures.isEmpty());
        showProgress();
        tree.repaint();
    }

    private void showProgress() {
        if (run == null) {
            return;
        }
        var results = run.tests();
        var root = results.root();
        var tests = root.tests();
        var left = root.count(State.WAITING) + root.count(State.RUNNING);
        progress.setIndeterminate(run.isRunning() && (tests == 0));
        progress.setMaximum(Math.max(1, tests));
        progress.setValue(run.isRunning() ? tests - left : Math.max(1, tests));
        progress.setForeground(Theme.color((root.state() == State.FAILED) ? Key.CONSOLE_ERROR : Key.CONSOLE_INPUT));
        if (tests == 0) {
            summary.setIcon(null);
            summary.setText(run.isRunning() ? "Getting the tests ready…" : "No tests ran");
            return;
        }
        summary.setIcon(iconOf(root.state()));
        summary.setText(results.summary() + ((tookNanos < 0) ? "" : ", in " + time(tookNanos / 1000)));
    }

    /**
     * Has a tree node show the results' children that the filters let through.
     */
    private void sync(DefaultMutableTreeNode node) {
        var wanted = new ArrayList<TestNode>();
        for (var child : ((TestNode) node.getUserObject()).children()) {
            if (isShown(child)) {
                wanted.add(child);
            }
        }
        if (slowest.isSelected() && !run.isRunning()) {
            wanted.sort(Comparator.comparingLong(TestNode::micros).reversed());
        }
        var same = 0;
        while ((same < wanted.size()) && (same < node.getChildCount()) &&
            (((DefaultMutableTreeNode) node.getChildAt(same)).getUserObject() == wanted.get(same))) {
            same++;
        }
        if (same < node.getChildCount()) {
            replaceChildren(node, wanted);
        } else if (same < wanted.size()) {
            var added = new int[wanted.size() - same];
            for (var i = same; i < wanted.size(); i++) {
                node.add(nodeFor(wanted.get(i)));
                added[i - same] = i;
            }
            model.nodesWereInserted(node, added);
            // The classes show at once, and what is in them when there is only one.
            if ((node.getLevel() == 0) || ((node.getLevel() == 1) && (top.getChildCount() == 1))) {
                tree.expandPath(new TreePath(node.getPath()));
            }
        }
        for (var i = 0; i < node.getChildCount(); i++) {
            sync((DefaultMutableTreeNode) node.getChildAt(i));
        }
    }

    private void replaceChildren(DefaultMutableTreeNode node, List<TestNode> wanted) {
        var path = new TreePath(node.getPath());
        var expanded = new ArrayList<TreePath>();
        var each = tree.getExpandedDescendants(path);
        while ((each != null) && each.hasMoreElements()) {
            expanded.add(each.nextElement());
        }
        node.removeAllChildren();
        for (var child : wanted) {
            node.add(nodeFor(child));
        }
        model.nodeStructureChanged(node);
        for (var one : expanded) {
            tree.expandPath(one);
        }
    }

    private DefaultMutableTreeNode nodeFor(TestNode test) {
        return shown.computeIfAbsent(test, DefaultMutableTreeNode::new);
    }

    private boolean isShown(TestNode test) {
        return switch (test.state()) {
            case PASSED -> passed.isSelected();
            case SKIPPED, ABORTED -> skipped.isSelected();
            default -> true;
        };
    }

    private TreePath pathOf(TestNode test) {
        var node = shown.get(test);
        return new TreePath((node == null) ? top.getPath() : node.getPath());
    }

    private static TestNode nodeOf(TreePath path) {
        return (TestNode) ((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject();
    }

    /**
     * The test or suite selected in the tree, or null.
     */
    TestNode selectedNode() {
        var path = tree.getSelectionPath();
        return (path == null) ? null : nodeOf(path);
    }

    /**
     * Selects a test, as decaf4j's choice rather than the user's.
     */
    void select(TestNode test) {
        selecting = true;
        try {
            var path = pathOf(test);
            tree.setSelectionPath(path);
            tree.scrollPathToVisible(path);
        } finally {
            selecting = false;
        }
        selected = null;
        show(test);
    }

    private void stepFailure(int by) {
        var failures = run.tests().failures();
        if (failures.isEmpty()) {
            return;
        }
        var at = failures.indexOf(selectedNode());
        // With none selected, back from the first: from there one step on is it, and one step back the last.
        var from = ((at < 0) && (by > 0)) ? -1 : Math.max(0, at);
        chosen = true;
        select(failures.get(Math.floorMod(from + by, failures.size())));
    }

    private void expandAll() {
        for (var row = 0; row < tree.getRowCount(); row++) {
            tree.expandRow(row);
        }
    }

    private void collapseAll() {
        for (var row = tree.getRowCount() - 1; row > 0; row--) {
            tree.collapseRow(row);
        }
    }

    private void menu(MouseEvent event) {
        if (!event.isPopupTrigger()) {
            return;
        }
        var path = tree.getClosestPathForLocation(event.getX(), event.getY());
        if (path == null) {
            return;
        }
        tree.setSelectionPath(path);
        menuFor(nodeOf(path)).show(tree, event.getX(), event.getY());
    }

    /**
     * What the menu offers for a test or suite.
     */
    JPopupMenu menuFor(TestNode test) {
        var menu = new JPopupMenu();
        var selector = test.selector();
        if (selector != null) {
            var again = new JMenuItem("Run '" + test.name() + "'", Icons.RUN);
            again.addActionListener(_ -> actions.runTests(run, List.of(selector), false));
            menu.add(again);
            var debug = new JMenuItem("Debug '" + test.name() + "'", Icons.DEBUG);
            debug.addActionListener(_ -> actions.runTests(run, List.of(selector), true));
            menu.add(debug);
        }
        if (test.className() != null) {
            var show = new JMenuItem("Go to Test");
            show.setAccelerator(KeyStroke.getKeyStroke("F4"));
            show.addActionListener(_ -> actions.showTest(run, test));
            menu.add(show);
        }
        var failure = test.failure();
        if (failure != null) {
            menu.addSeparator();
            if (failure.hasDifference()) {
                var difference = new JMenuItem("Show Difference", Icons.DIFF);
                difference.addActionListener(_ -> showDifference(test.name(), failure.expected(), failure.actual()));
                menu.add(difference);
            }
            var copy = new JMenuItem("Copy Stack Trace", Icons.COPY);
            copy.addActionListener(_ -> {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(failure.trace()), null);
            });
            menu.add(copy);
        }
        return menu;
    }

    /**
     * Shows two values that should have been equal in the diff window.
     */
    static DiffFrame showDifference(String test, String expected, String actual) {
        var name = test.replaceAll("[/\\\\]", "_") + ".txt";
        var frame = new DiffFrame(Version.of("Expected", name, expected), Version.of("Actual", name, actual));
        frame.setVisible(true);
        return frame;
    }

    static Icon iconOf(State state) {
        return switch (state) {
            case WAITING -> Icons.TEST_WAITING;
            case RUNNING -> Icons.TEST_RUNNING;
            case PASSED -> Icons.TEST_PASSED;
            case FAILED -> Icons.TEST_FAILED;
            case ABORTED, SKIPPED -> Icons.TEST_SKIPPED;
            case STOPPED -> Icons.TEST_STOPPED;
        };
    }

    /**
     * A time as people say it: {@code 12 ms}, {@code 1.4 s}, {@code 2 min 5 s}.
     */
    static String time(long micros) {
        if (micros < 1000) {
            return "<1 ms";
        }
        var millis = micros / 1000;
        if (millis < 1000) {
            return millis + " ms";
        }
        if (millis < 60_000) {
            return String.format(Locale.ROOT, "%.1f s", millis / 1000.0);
        }
        return (millis / 60_000) + " min " + ((millis / 1000) % 60) + " s";
    }

    /**
     * The rows the tree shows, indented, each with its state, for tests.
     */
    List<String> rows() {
        var rows = new ArrayList<String>();
        for (var row = 0; row < tree.getRowCount(); row++) {
            var path = tree.getPathForRow(row);
            rows.add("  ".repeat(path.getPathCount() - 1) + nodeOf(path) + " " + nodeOf(path).state());
        }
        return rows;
    }

    String summary() {
        return summary.getText();
    }

    AbstractButton passedButton() {
        return passed;
    }

    AbstractButton rerunFailedButton() {
        return rerunFailed;
    }

    JTree tree() {
        return tree;
    }

    private static JButton button(Icon icon, String tip, Runnable action) {
        var button = new JButton(icon);
        button.setToolTipText(tip);
        button.setFocusable(false);
        button.addActionListener(_ -> action.run());
        return button;
    }

    private static JToggleButton toggle(Icon icon, String tip, boolean on) {
        var button = new JToggleButton(icon, on);
        button.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
        button.setToolTipText(tip);
        button.setFocusable(false);
        return button;
    }

    /**
     * The tree, with the time each test took at its right edge.
     */
    private static final class Tree extends JTree {

        private static final int MARGIN = 10;

        private Tree(DefaultTreeModel model) {
            super(model);
            setShowsRootHandles(true);
            getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
            setToggleClickCount(0);
            ToolTipManager.sharedInstance().registerComponent(this);
            setCellRenderer(new DefaultTreeCellRenderer() {
                @Override
                public Component getTreeCellRendererComponent(JTree tree,
                                                              Object value,
                                                              boolean selected,
                                                              boolean expanded,
                                                              boolean leaf,
                                                              int row,
                                                              boolean focused) {
                    super.getTreeCellRendererComponent(tree, value, selected, expanded, leaf, row, focused);
                    if (((DefaultMutableTreeNode) value).getUserObject() instanceof TestNode test) {
                        setText(test.name().replace('\n', ' '));
                        setIcon(iconOf(test.state()));
                    }
                    return this;
                }
            });
        }

        @Override
        public String getToolTipText(MouseEvent event) {
            var path = getPathForLocation(event.getX(), event.getY());
            if ((path == null) || !(((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject() instanceof TestNode test)) {
                return null;
            }
            return (test.state() == State.SKIPPED) ? test.reason() : test.className();
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            var g = (Graphics2D) graphics;
            CodeEditor.applyTextHints(g);
            var clip = g.getClipBounds();
            g.setFont(getFont());
            var metrics = g.getFontMetrics();
            var right = getVisibleRect().x + getVisibleRect().width - MARGIN;
            var first = Math.max(0, getClosestRowForLocation(0, clip.y));
            for (var row = first; row < getRowCount(); row++) {
                var bounds = getRowBounds(row);
                if ((bounds == null) || (bounds.y > clip.y + clip.height)) {
                    break;
                }
                var micros = nodeOf(getPathForRow(row)).micros();
                if (micros >= 0) {
                    var text = time(micros);
                    var x = right - metrics.stringWidth(text);
                    if (x > bounds.x + bounds.width + MARGIN) {
                        g.setColor(isRowSelected(row) ? getForeground() : Theme.hint());
                        g.drawString(text, x, bounds.y + ((bounds.height - metrics.getHeight()) / 2) + metrics.getAscent());
                    }
                }
            }
        }
    }
}
