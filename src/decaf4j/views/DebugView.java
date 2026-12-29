package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.controllers.RunController;
import decaf4j.debug.DebugSession;
import decaf4j.debug.Frame;
import decaf4j.debug.Pause;
import decaf4j.debug.ThreadInfo;
import decaf4j.debug.Variable;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.EventObject;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.AbstractCellEditor;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.JToolBar;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.event.TreeWillExpandListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeCellEditor;
import javax.swing.tree.TreePath;

/**
 * The debugger of one debugged run, as a tab of the run panel: buttons that resume, pause and step the program, and two
 * tabs. "Debugger" shows, while the program is stopped, its threads, the stack of the chosen thread, and what the chosen
 * frame sees (its variables, and watches: expressions typed into the field above them, worked out again at every stop);
 * "Console" is the program's console. A variable, a field that is not final, an array element, or a watch that names
 * one, can be set to the value of an expression: F2 or Set Value in its menu edits it in place, Enter sets it.
 */
final class DebugView extends JPanel {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    /**
     * What the view needs from the window: the debugger, and a way to show a frame's line in the editor.
     */
    interface Debugger {

        RunController controller();

        /**
         * Shows the source line of a frame, or says it has none; null clears the line shown.
         */
        void showFrame(RunController.Run run, Frame frame);

        /**
         * Puts the code of the classes changed since the program was compiled into it.
         */
        void reload(RunController.Run run);
    }

    private static final String DEBUGGER_TAB = "Debugger";
    private static final String CONSOLE_TAB = "Console";
    private static final String TESTS_TAB = "Tests";

    /**
     * A row of the variables tree: a variable, or a watch with the expression it shows.
     */
    private value record Row(Variable variable, String watch) {
    }

    private final Debugger debugger;
    private final ConsoleView console;

    /**
     * The results, when the program runs tests, with the console in them; null when it does not.
     */
    private final TestView tests;
    private final JTabbedPane tabs = new JTabbedPane();
    private final JLabel status = new JLabel("Starting");
    private boolean statusIsProblem;
    private final DefaultComboBoxModel<ThreadInfo> threadModel = new DefaultComboBoxModel<>();
    private final JComboBox<ThreadInfo> threads = new JComboBox<>(threadModel);
    private final DefaultListModel<Frame> frameModel = new DefaultListModel<>();
    private final JList<Frame> frames = new JList<>(frameModel);
    private final DefaultMutableTreeNode rootNode = new DefaultMutableTreeNode();
    private final DefaultTreeModel treeModel = new DefaultTreeModel(rootNode) {
        @Override
        public void valueForPathChanged(TreePath path, Object newValue) {
            // The tree's editor finished: the text is an expression to set the row to, not the row's new user object.
            setValue((DefaultMutableTreeNode) path.getLastPathComponent(), (String) newValue);
        }
    };
    private final JTree tree = new JTree(treeModel) {
        @Override
        public boolean isPathEditable(TreePath path) {
            return canSet(path);
        }
    };
    private final ValueEditor valueEditor = new ValueEditor();
    private final JTextField expression = new JTextField();
    private final List<String> watches = new ArrayList<>();
    private final JButton resume;
    private final JButton pause;
    private final JButton stepOver;
    private final JButton stepInto;
    private final JButton stepOut;
    private final JButton stop;
    private RunController.Run run;
    private boolean listing;

    /**
     * Counts the stops and frame choices, so answers to an earlier one that arrive late are dropped.
     */
    private int generation;

    DebugView(ConsoleView.Actions actions, Debugger debugger) {
        this(actions, debugger, null);
    }

    /**
     * A debugger with {@code tests}, when not null, in place of its console.
     */
    DebugView(ConsoleView.Actions actions, Debugger debugger, TestView tests) {
        super(new BorderLayout());
        this.debugger = debugger;
        this.tests = tests;
        console = (tests == null) ? new ConsoleView(actions) : tests.console();
        resume = button(Icons.RESUME, null, () -> controller().resume(run));
        pause = button(Icons.PAUSE, null, () -> controller().pause(run));
        stepOver = button(Icons.STEP_OVER, null, () -> step(DebugSession.Step.OVER));
        stepInto = button(Icons.STEP_INTO, null, () -> step(DebugSession.Step.INTO));
        stepOut = button(Icons.STEP_OUT, null, () -> step(DebugSession.Step.OUT));
        stop = button(Icons.STOP, null, () -> actions.stop(run));
        Keymap.tooltip(resume, IdeAction.RESUME, "Resume Program", "");
        Keymap.tooltip(pause, IdeAction.PAUSE, "Pause Program", "");
        Keymap.tooltip(stepOver, IdeAction.STEP_OVER, "Step Over", "");
        Keymap.tooltip(stepInto, IdeAction.STEP_INTO, "Step Into", "");
        Keymap.tooltip(stepOut, IdeAction.STEP_OUT, "Step Out", "");
        Keymap.tooltip(stop, IdeAction.STOP, "Stop", ": ends the program, or detaches from a JVM attached to");
        var rerun = button(Icons.RERUN, "Rerun", () -> actions.rerun(run));
        var tools = new JToolBar();
        tools.setFloatable(false);
        for (var each : List.of(rerun, resume, pause, stop)) {
            tools.add(each);
        }
        tools.addSeparator();
        for (var each : List.of(stepOver, stepInto, stepOut)) {
            tools.add(each);
        }
        tools.addSeparator();
        var reload = button(Icons.REFRESH, null, () -> debugger.reload(run));
        Keymap.tooltip(reload, IdeAction.RELOAD_CLASSES, "Reload Changed Classes", ": new code in the running program");
        tools.add(reload);
        tools.addSeparator();
        status.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
        Theme.follow(status, () -> status.setForeground(statusIsProblem ? Theme.problem() : Theme.hint()));
        tools.add(status);

        threads.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
                super.getListCellRendererComponent(list, value, index, selected, focused);
                if (value instanceof ThreadInfo thread) {
                    setText(thread.label());
                }
                return this;
            }
        });
        threads.addActionListener(_ -> {
            if (!listing && (threads.getSelectedItem() instanceof ThreadInfo thread) && (run != null)) {
                var asked = ++generation;
                controller().frames(run, thread.id(), list -> {
                    if (asked == generation) {
                        showFrames(list);
                    }
                });
            }
        });
        frames.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        frames.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
                super.getListCellRendererComponent(list, value, index, selected, focused);
                if (value instanceof Frame frame) {
                    setText(frame.label());
                    if (!selected && ((frame.sourcePath() == null) || (frame.line() < 0))) {
                        setForeground(Theme.hint());
                    }
                }
                return this;
            }
        });
        frames.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && !listing) {
                frameChosen();
            }
        });
        var left = new JPanel(new BorderLayout());
        left.add(threads, BorderLayout.NORTH);
        left.add(new JScrollPane(frames), BorderLayout.CENTER);

        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.setCellRenderer(new RowRenderer());
        tree.addTreeWillExpandListener(new TreeWillExpandListener() {
            @Override
            public void treeWillExpand(TreeExpansionEvent event) {
                loadChildren((DefaultMutableTreeNode) event.getPath().getLastPathComponent());
            }

            @Override
            public void treeWillCollapse(TreeExpansionEvent event) {
                // Children stay loaded until the next stop.
            }
        });
        tree.setEditable(true);
        tree.setInvokesStopCellEditing(true);
        tree.setCellEditor(valueEditor);
        tree.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_F2, 0), "set-value");
        tree.getActionMap().put("set-value", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                startSetValue();
            }
        });
        tree.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "remove-watch");
        tree.getActionMap().put("remove-watch", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                removeSelectedWatch();
            }
        });
        tree.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                treeMenu(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                treeMenu(event);
            }
        });
        Theme.followEditorFont(expression);
        expression.putClientProperty(
            FlatClientProperties.PLACEHOLDER_TEXT,
            "Evaluate an expression (Enter), such as order.items().size() * 2: it stays as a watch"
        );
        expression.addActionListener(_ -> addWatch(expression.getText()));
        var right = new JPanel(new BorderLayout());
        right.add(expression, BorderLayout.NORTH);
        right.add(new JScrollPane(tree), BorderLayout.CENTER);
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setResizeWeight(0.4);
        split.setBorder(BorderFactory.createEmptyBorder());
        withoutF8(split);

        tabs.addTab(DEBUGGER_TAB, split);
        if (tests == null) {
            tabs.addTab(CONSOLE_TAB, console);
        } else {
            tabs.addTab(TESTS_TAB, tests);
        }
        tabs.setSelectedIndex(1);
        add(tools, BorderLayout.NORTH);
        add(tabs, BorderLayout.CENTER);
        running("Starting");
    }

    /**
     * Takes F8, Step Over, back from a split pane, which uses it to move its divider.
     */
    static void withoutF8(JSplitPane split) {
        split.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_F8, 0), "none");
    }

    /**
     * Shows a new run of the configuration; the watches stay.
     */
    void attach(RunController.Run newRun) {
        run = newRun;
        if (tests == null) {
            console.attach(newRun);
        } else {
            tests.attach(newRun);
        }
        stop.setEnabled(true);
        clearStop();
        running("Starting");
        tabs.setSelectedIndex(1);
    }

    RunController.Run run() {
        return run;
    }

    TestView tests() {
        return tests;
    }

    ConsoleView console() {
        return console;
    }

    /**
     * The program stopped: shows its threads and the stopped thread's stack, and the top frame.
     */
    void paused(Pause stopped) {
        showStatus(stopped.reason(), false);
        listing = true;
        try {
            threadModel.removeAllElements();
            ThreadInfo current = null;
            for (var thread : stopped.threads()) {
                threadModel.addElement(thread);
                if (thread.id() == stopped.threadId()) {
                    current = thread;
                }
            }
            threadModel.setSelectedItem(current);
        } finally {
            listing = false;
        }
        generation++;
        showFrames(stopped.frames());
        setStepping(true);
        tabs.setSelectedIndex(0);
    }

    /**
     * The program runs again: what it showed while stopped no longer holds.
     */
    void resumed() {
        clearStop();
        running("Running");
    }

    /**
     * The run ended: nothing can be stepped or stopped any more.
     */
    void finished() {
        if (tests == null) {
            console.finished();
        } else {
            tests.finished();
        }
        clearStop();
        stop.setEnabled(false);
        resume.setEnabled(false);
        pause.setEnabled(false);
        showStatus((run.exitCode() == null) ? "Ended" : "Ended with exit code " + run.exitCode(), false);
    }

    /**
     * Puts an expression in the field and shows the debugger, as Evaluate Expression (Alt+F8) does.
     */
    void evaluate(String text) {
        tabs.setSelectedIndex(0);
        if ((text != null) && !text.isBlank()) {
            expression.setText(text.strip());
        }
        expression.requestFocusInWindow();
        expression.selectAll();
    }

    /**
     * The thread the step buttons step: the one chosen above the stack; -1 when none is.
     */
    long selectedThread() {
        return (threads.getSelectedItem() instanceof ThreadInfo thread) ? thread.id() : -1;
    }

    void step(DebugSession.Step how) {
        var thread = selectedThread();
        if ((run != null) && (run.pause() != null) && (thread >= 0)) {
            controller().step(run, thread, how);
        }
    }

    /**
     * The rows of the variables tree as shown: each top-level row's name and text, for tests.
     */
    List<Variable> shownVariables() {
        var rows = new ArrayList<Variable>();
        for (var i = 0; i < rootNode.getChildCount(); i++) {
            if (((DefaultMutableTreeNode) rootNode.getChildAt(i)).getUserObject() instanceof Row(var variable, _)) {
                rows.add(variable);
            }
        }
        return rows;
    }

    /**
     * The rows under a row, found by the names of the rows down to it, loading them as opening it does, for tests; null
     * until they arrived.
     */
    List<Variable> expand(String... path) {
        var node = nodeAt(path);
        if (node == null) {
            return null;
        }
        tree.expandPath(new TreePath(node.getPath()));
        var children = new ArrayList<Variable>();
        for (var j = 0; j < node.getChildCount(); j++) {
            if (((DefaultMutableTreeNode) node.getChildAt(j)).getUserObject() instanceof Row(var child, _)) {
                children.add(child);
            } else {
                return null;
            }
        }
        return children;
    }

    /**
     * The row shown at a path of row names, for tests; null when there is none.
     */
    Variable shownVariable(String... path) {
        var node = nodeAt(path);
        return ((node != null) && (node.getUserObject() instanceof Row(var variable, _))) ? variable : null;
    }

    /**
     * Starts editing the row at a path of row names as F2 does, for tests. Returns false when the row cannot be set.
     */
    boolean editValue(String... path) {
        var node = nodeAt(path);
        if (node == null) {
            return false;
        }
        tree.setSelectionPath(new TreePath(node.getPath()));
        startSetValue();
        return tree.isEditing();
    }

    /**
     * The text the editor of a row shows, for tests; null when no row is being edited.
     */
    String editorText() {
        return tree.isEditing() ? valueEditor.field.getText() : null;
    }

    /**
     * Types an expression into the row being edited and presses Enter, for tests.
     */
    void typeValue(String expression) {
        valueEditor.field.setText(expression);
        valueEditor.field.postActionEvent();
    }

    /**
     * Shows the program's console, for tests.
     */
    void showConsole() {
        tabs.setSelectedIndex(1);
    }

    private DefaultMutableTreeNode nodeAt(String... path) {
        var node = rootNode;
        for (var name : path) {
            DefaultMutableTreeNode found = null;
            for (var i = 0; (i < node.getChildCount()) && (found == null); i++) {
                var child = (DefaultMutableTreeNode) node.getChildAt(i);
                if ((child.getUserObject() instanceof Row(var variable, var watch)) && name.equals(label(variable, watch))) {
                    found = child;
                }
            }
            if (found == null) {
                return null;
            }
            node = found;
        }
        return node;
    }

    List<Frame> shownFrames() {
        var list = new ArrayList<Frame>();
        for (var i = 0; i < frameModel.size(); i++) {
            list.add(frameModel.get(i));
        }
        return list;
    }

    String status() {
        return status.getText();
    }

    JTextField expressionField() {
        return expression;
    }

    boolean showsDebugger() {
        return tabs.getSelectedIndex() == 0;
    }

    boolean canStep() {
        return stepOver.isEnabled();
    }

    private RunController controller() {
        return debugger.controller();
    }

    private void running(String text) {
        showStatus(text, false);
        setStepping(false);
    }

    private void showStatus(String text, boolean problem) {
        status.setText(text);
        statusIsProblem = problem;
        status.setForeground(problem ? Theme.problem() : Theme.hint());
    }

    private void setStepping(boolean stopped) {
        resume.setEnabled(stopped);
        pause.setEnabled(!stopped && (run != null) && run.isRunning());
        stepOver.setEnabled(stopped);
        stepInto.setEnabled(stopped);
        stepOut.setEnabled(stopped);
    }

    private void clearStop() {
        tree.cancelEditing();
        generation++;
        listing = true;
        try {
            threadModel.removeAllElements();
            frameModel.clear();
        } finally {
            listing = false;
        }
        rootNode.removeAllChildren();
        treeModel.reload();
        if (run != null) {
            debugger.showFrame(run, null);
        }
    }

    private void showFrames(List<Frame> list) {
        listing = true;
        try {
            frameModel.clear();
            for (var frame : list) {
                frameModel.addElement(frame);
            }
        } finally {
            listing = false;
        }
        if (!list.isEmpty()) {
            frames.setSelectedIndex(0);
            frameChosen();
        } else {
            rootNode.removeAllChildren();
            treeModel.reload();
        }
    }

    /**
     * Shows the chosen frame's line, and what it sees: the watches first, then its variables.
     */
    private void frameChosen() {
        var frame = frames.getSelectedValue();
        var thread = selectedThread();
        if ((frame == null) || (thread < 0) || (run == null)) {
            return;
        }
        debugger.showFrame(run, frame);
        var asked = ++generation;
        rootNode.removeAllChildren();
        treeModel.reload();
        var pending = new ArrayList<Row>();
        Consumer<List<Variable>> showVariables = variables -> {
            if (asked != generation) {
                return;
            }
            for (var variable : variables) {
                pending.add(new Row(variable, null));
            }
            fill(pending);
        };
        if (watches.isEmpty()) {
            controller().variables(run, thread, frame.index(), showVariables);
            return;
        }
        var results = new Variable[watches.size()];
        var remaining = new int[] {watches.size()};
        for (var i = 0; i < watches.size(); i++) {
            var at = i;
            var watch = watches.get(i);
            controller().evaluate(run, thread, frame.index(), watch, result -> {
                results[at] = result;
                if (--remaining[0] == 0) {
                    for (var w = 0; w < results.length; w++) {
                        pending.add(new Row(results[w], watches.get(w)));
                    }
                    controller().variables(run, thread, frame.index(), showVariables);
                }
            });
        }
    }

    private void fill(List<Row> rows) {
        rootNode.removeAllChildren();
        for (var row : rows) {
            rootNode.add(node(row));
        }
        treeModel.reload();
    }

    private static DefaultMutableTreeNode node(Row row) {
        var node = new DefaultMutableTreeNode(row);
        if (row.variable().expandable()) {
            node.add(new DefaultMutableTreeNode("loading…"));
        }
        return node;
    }

    private void loadChildren(DefaultMutableTreeNode node) {
        if ((node.getChildCount() != 1) || (((DefaultMutableTreeNode) node.getFirstChild()).getUserObject() instanceof Row)) {
            return;
        }
        if (!(node.getUserObject() instanceof Row(var variable, _)) || (run == null)) {
            return;
        }
        var thread = selectedThread();
        var asked = generation;
        controller().children(run, thread, variable, children -> {
            if ((asked != generation) || (node.getParent() == null)) {
                return;
            }
            node.removeAllChildren();
            for (var child : children) {
                node.add(node(new Row(child, null)));
            }
            treeModel.nodeStructureChanged(node);
        });
    }

    private void addWatch(String text) {
        var watch = text.strip();
        if (watch.isEmpty()) {
            return;
        }
        if (!watches.contains(watch)) {
            watches.add(watch);
        }
        expression.setText("");
        if (frames.getSelectedValue() != null) {
            frameChosen();
        }
    }

    private void removeSelectedWatch() {
        var path = tree.getSelectionPath();
        if ((path != null) && (path.getLastPathComponent() instanceof DefaultMutableTreeNode node)) {
            if ((node.getUserObject() instanceof Row(_, var watch)) && (watch != null)) {
                watches.remove(watch);
                node.removeFromParent();
                treeModel.reload();
            }
        }
    }

    private void treeMenu(MouseEvent event) {
        if (!event.isPopupTrigger()) {
            return;
        }
        var path = tree.getPathForLocation(event.getX(), event.getY());
        if ((path == null) || !(path.getLastPathComponent() instanceof DefaultMutableTreeNode node)) {
            return;
        }
        tree.setSelectionPath(path);
        if (!(node.getUserObject() instanceof Row(var variable, var watch))) {
            return;
        }
        var menu = new JPopupMenu();
        if (canSet(path)) {
            var set = new JMenuItem("Set Value… (F2)");
            set.addActionListener(_ -> startSetValue());
            menu.add(set);
        }
        if (watch != null) {
            var remove = new JMenuItem("Remove Watch (Delete)");
            remove.addActionListener(_ -> removeSelectedWatch());
            menu.add(remove);
        } else {
            var add = new JMenuItem("Add to Watches");
            add.addActionListener(_ -> addWatch(watchExpression(node)));
            menu.add(add);
        }
        var copy = new JMenuItem("Copy Value");
        copy.addActionListener(_ -> {
            var selection = new StringSelection(variable.text());
            getToolkit().getSystemClipboard().setContents(selection, null);
        });
        menu.add(copy);
        menu.show(tree, event.getX(), event.getY());
    }

    /**
     * Whether the row at a path can be set now: its value is kept in a variable, a field or an element, and the
     * program is stopped.
     */
    private boolean canSet(TreePath path) {
        var stopped = (run != null) && (run.pause() != null) && (selectedThread() >= 0) && (frames.getSelectedValue() != null);
        return stopped &&
            (path != null) &&
            (path.getLastPathComponent() instanceof DefaultMutableTreeNode node) &&
            (node.getUserObject() instanceof Row(var variable, _)) &&
            variable.canSet();
    }

    private void startSetValue() {
        var path = tree.getSelectionPath();
        if (canSet(path)) {
            tree.scrollPathToVisible(path);
            tree.startEditingAtPath(path);
        }
    }

    /**
     * Sets a row to the value of an expression, worked out in the chosen frame. Then shows the row as it is now, the
     * rows above it again (an array shows its elements), and works out the watches again; or says why it could not.
     */
    private void setValue(DefaultMutableTreeNode node, String expression) {
        var frame = frames.getSelectedValue();
        var thread = selectedThread();
        if (!(node.getUserObject() instanceof Row(var variable, var watch)) || (frame == null) || (thread < 0) || (run == null)) {
            return;
        }
        if (expression.isBlank()) {
            return;
        }
        var asked = generation;
        controller().setValue(run, thread, frame.index(), variable, expression.strip(), result -> {
            if ((asked != generation) || (node.getParent() == null)) {
                return;
            }
            if (result.error()) {
                showStatus("Cannot set " + watchExpression(node) + ": " + result.text(), true);
                return;
            }
            showStatus("Set " + watchExpression(node) + " = " + result.text(), false);
            node.setUserObject(new Row(result, watch));
            node.removeAllChildren();
            if (result.expandable()) {
                node.add(new DefaultMutableTreeNode("loading…"));
            }
            treeModel.nodeStructureChanged(node);
            for (var above = node.getParent(); above != rootNode; above = above.getParent()) {
                refreshRow((DefaultMutableTreeNode) above, thread, asked);
            }
            reevaluateWatches(node, thread, frame.index(), asked);
        });
    }

    private void refreshRow(DefaultMutableTreeNode node, long thread, int asked) {
        if (!(node.getUserObject() instanceof Row(var variable, var watch))) {
            return;
        }
        controller().refresh(run, thread, variable, fresh -> {
            if ((asked == generation) && (node.getParent() != null)) {
                node.setUserObject(new Row(fresh, watch));
                treeModel.nodeChanged(node);
            }
        });
    }

    /**
     * Works out again the watches other than the one a row set is under, whose values may have changed with it.
     */
    private void reevaluateWatches(DefaultMutableTreeNode set, long thread, int frameIndex, int asked) {
        for (var i = 0; i < rootNode.getChildCount(); i++) {
            var node = (DefaultMutableTreeNode) rootNode.getChildAt(i);
            if (set.isNodeAncestor(node) || !(node.getUserObject() instanceof Row(_, var watch)) || (watch == null)) {
                continue;
            }
            controller().evaluate(run, thread, frameIndex, watch, result -> {
                if ((asked == generation) && (node.getParent() != null)) {
                    node.setUserObject(new Row(result, watch));
                    node.removeAllChildren();
                    if (result.expandable()) {
                        node.add(new DefaultMutableTreeNode("loading…"));
                    }
                    treeModel.nodeStructureChanged(node);
                }
            });
        }
    }

    private static String label(Variable variable, String watch) {
        return (watch == null) ? variable.name() : watch;
    }

    /**
     * The expression that reads a row: its name, after its parents' as fields or elements, as {@code order.items[2]}.
     */
    private static String watchExpression(DefaultMutableTreeNode node) {
        var parts = new ArrayList<String>();
        for (var each = node; (each != null) && (each.getUserObject() instanceof Row(var variable, var watch)); ) {
            if (watch != null) {
                parts.addFirst(watch);
                break;
            }
            if (!variable.name().equals("static")) {
                parts.addFirst(variable.name());
            }
            each = (DefaultMutableTreeNode) each.getParent();
        }
        var text = new StringBuilder();
        for (var part : parts) {
            if (part.startsWith("[") || text.isEmpty()) {
                text.append(part);
            } else {
                text.append('.').append(part);
            }
        }
        return text.toString();
    }

    private static JButton button(Icon icon, String tip, Runnable action) {
        var button = new JButton(icon);
        button.setToolTipText(tip);
        button.setFocusable(false);
        button.addActionListener(_ -> action.run());
        return button;
    }

    /**
     * Edits a row in place: its name, and a field holding the value as Java writes it, to be replaced by an expression.
     * Editing starts only from F2 or the menu, never from clicks, which open rows.
     */
    private final class ValueEditor extends AbstractCellEditor implements TreeCellEditor {

        private final JTextField field = new JTextField();
        private final JLabel name = new JLabel();
        private final JPanel panel = new JPanel(new BorderLayout());

        ValueEditor() {
            Theme.followEditorFont(field);
            field.addActionListener(_ -> stopCellEditing());
            field.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "cancel-edit");
            field.getActionMap().put("cancel-edit", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent event) {
                    cancelCellEditing();
                }
            });
            panel.setOpaque(false);
            panel.add(name, BorderLayout.WEST);
            panel.add(field, BorderLayout.CENTER);
        }

        @Override
        public Component getTreeCellEditorComponent(JTree editedTree,
                                                    Object value,
                                                    boolean selected,
                                                    boolean expanded,
                                                    boolean leaf,
                                                    int row) {
            var text = "";
            var label = "";
            if ((value instanceof DefaultMutableTreeNode node) && (node.getUserObject() instanceof Row(var variable, var watch))) {
                text = variable.literal();
                label = DebugView.label(variable, watch) + " = ";
            }
            name.setText(label);
            field.setText(text);
            field.setColumns(Math.max(24, Math.min(text.length() + 4, 80)));
            field.selectAll();
            SwingUtilities.invokeLater(field::requestFocusInWindow);
            return panel;
        }

        @Override
        public Object getCellEditorValue() {
            return field.getText();
        }

        @Override
        public boolean isCellEditable(EventObject event) {
            return event == null;
        }
    }

    /**
     * A row as {@code name = value}, with the declared type after it in grey and errors in red.
     */
    private static final class RowRenderer extends DefaultTreeCellRenderer {

        @Override
        public Component getTreeCellRendererComponent(JTree tree,
                                                      Object value,
                                                      boolean selected,
                                                      boolean expanded,
                                                      boolean leaf,
                                                      int row,
                                                      boolean focused) {
            super.getTreeCellRendererComponent(tree, value, selected, expanded, leaf, row, focused);
            setIcon(null);
            if (!(value instanceof DefaultMutableTreeNode node) || !(node.getUserObject() instanceof Row(var variable, var watch))) {
                return this;
            }
            var name = HTML.escape(variable.name());
            var text = HTML.escape(variable.text());
            var color = variable.error() ? hex(Theme.problem()) : hex(getForeground());
            var html = new StringBuilder("<html>");
            if (watch != null) {
                html.append("<font color='").append(hex(Theme.lookLink())).append("'>⊙ </font>");
            }
            if (!name.isEmpty()) {
                html.append("<b>").append(name).append("</b> = ");
            }
            html.append("<font color='").append(color).append("'>").append(text).append("</font>");
            if (!variable.type().isEmpty() && (variable.value() != null)) {
                var grey = hex(Theme.hint());
                html.append(" <font color='").append(grey).append("'>").append(HTML.escape(variable.type())).append("</font>");
            }
            setText(html.append("</html>").toString());
            setToolTipText(variable.text());
            return this;
        }

        private static String hex(Color color) {
            return String.format("#%06X", color.getRGB() & 0xFFFFFF);
        }
    }
}
