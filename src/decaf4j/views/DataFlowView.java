package decaf4j.views;

import decaf4j.analysis.DataFlow;
import decaf4j.analysis.DataFlow.Place;
import decaf4j.models.Pos;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.event.TreeWillExpandListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;

/**
 * The data flow panel, as IntelliJ IDEA's Analyze Data Flow tool window: a tree from the variable, method or expression
 * asked about, whose places have as children where their value came from (to here) or where it goes (from here). A
 * place's children are worked out when it is first expanded; a place already above it in the tree is marked and not
 * followed again. Double-clicking a place, or Enter, shows it in the editor.
 */
final class DataFlowView extends JPanel {

    /**
     * What the panel asks of the window.
     */
    interface Actions {

        /**
         * Works out the step from what is between {@code start} and {@code end} in a file; {@code fresh} for a new
         * tree. {@code done} gets the step on the event dispatch thread, null when nothing there has a data flow, and
         * {@code failed} why it could not be worked out.
         */
        void step(Path file,
                  Pos start,
                  Pos end,
                  DataFlow.Direction direction,
                  boolean fresh,
                  Consumer<DataFlow> done,
                  Consumer<String> failed);

        void open(Path file, Pos start, Pos end);
    }

    /**
     * A place in the tree, and whether it is already above itself, so that it is not followed again.
     */
    private value record Row(Place place, boolean repeated) {
    }

    private static final String ANALYSING = "Analysing…";

    private final Actions actions;
    private final JLabel title = new JLabel(" ");
    private final JLabel status = new JLabel();
    private final DefaultMutableTreeNode root = new DefaultMutableTreeNode();
    private final DefaultTreeModel model = new DefaultTreeModel(root);
    private final JTree tree = new JTree(model);

    /**
     * The places whose children have been asked for. Compared by identity: two places of a tree may hold the same text.
     */
    private final Set<DefaultMutableTreeNode> asked = Collections.newSetFromMap(new IdentityHashMap<>());

    private DataFlow.Direction direction = DataFlow.Direction.TO_HERE;
    private int generation;
    private int pending;

    DataFlowView(Actions actions) {
        super(new BorderLayout());
        this.actions = actions;
        var header = new JPanel(new BorderLayout());
        header.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        header.add(title, BorderLayout.WEST);
        status.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 0));
        Theme.follow(status, () -> status.setForeground(Theme.hint()));
        header.add(status, BorderLayout.CENTER);
        add(header, BorderLayout.NORTH);

        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        tree.setCellRenderer(new Renderer());
        Theme.follow(tree, () -> tree.setRowHeight(tree.getFontMetrics(tree.getFont()).getHeight() + 4));
        tree.addTreeWillExpandListener(new TreeWillExpandListener() {
            @Override
            public void treeWillExpand(TreeExpansionEvent event) {
                if (event.getPath().getLastPathComponent() instanceof DefaultMutableTreeNode node) {
                    load(node);
                }
            }

            @Override
            public void treeWillCollapse(TreeExpansionEvent event) {
            }
        });
        tree.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2) {
                    open(tree.getPathForLocation(event.getX(), event.getY()));
                }
            }
        });
        tree.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "decaf4j.openPlace");
        tree.getActionMap().put("decaf4j.openPlace", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                open(tree.getSelectionPath());
            }
        });
        var scroll = new JScrollPane(tree);
        scroll.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.hint()));
        add(scroll, BorderLayout.CENTER);
    }

    /**
     * Starts a tree from what is at {@code pos} in a file, dropping the one shown.
     */
    void show(Path file, Pos pos, DataFlow.Direction direction) {
        this.direction = direction;
        var shown = ++generation;
        pending = 0;
        asked.clear();
        root.removeAllChildren();
        root.add(new DefaultMutableTreeNode(ANALYSING));
        model.nodeStructureChanged(root);
        title.setText(heading() + "…");
        ask(file, pos, pos, true, flow -> {
            root.removeAllChildren();
            if (flow == null) {
                title.setText(heading());
                root.add(new DefaultMutableTreeNode("Nothing at the caret has a data flow: put it on a variable or a method"));
                model.nodeStructureChanged(root);
                return;
            }
            title.setText(heading() + ": " + flow.description());
            var top = new DefaultMutableTreeNode(new Row(flow.subject(), false));
            asked.add(top);
            root.add(top);
            fill(top, flow);
            model.nodeStructureChanged(root);
            tree.expandPath(new TreePath(top.getPath()));
            tree.setSelectionRow(0);
        }, shown);
    }

    private String heading() {
        return (direction == DataFlow.Direction.TO_HERE) ? "Data flow to here" : "Data flow from here";
    }

    /**
     * Asks for a place's children the first time it is expanded.
     */
    private void load(DefaultMutableTreeNode node) {
        if (!(node.getUserObject() instanceof Row row) || !asked.add(node)) {
            return;
        }
        var place = row.place();
        ask(place.file(), place.start(), place.end(), false, flow -> {
            node.removeAllChildren();
            if (flow != null) {
                fill(node, flow);
            }
            model.nodeStructureChanged(node);
            if (node.getChildCount() > 0) {
                tree.expandPath(new TreePath(node.getPath()));
            }
        }, generation);
    }

    private void ask(Path file, Pos start, Pos end, boolean fresh, Consumer<DataFlow> done, int shown) {
        pending++;
        status.setText(ANALYSING);
        actions.step(file, start, end, direction, fresh, flow -> {
            if (shown != generation) {
                return;
            }
            finished();
            done.accept(flow);
        }, problem -> {
            if (shown != generation) {
                return;
            }
            finished();
            status.setText(problem);
        });
    }

    private void finished() {
        pending--;
        if (pending <= 0) {
            pending = 0;
            status.setText("");
        }
    }

    /**
     * Adds a step's places under a node: one already above it is marked and not followed again, and one the flow goes
     * on from gets a row saying it is being analysed until it is expanded.
     */
    private void fill(DefaultMutableTreeNode node, DataFlow flow) {
        for (var place : flow.places()) {
            var repeated = above(node, place);
            var child = new DefaultMutableTreeNode(new Row(place, repeated));
            if (!repeated && !place.leaf()) {
                child.add(new DefaultMutableTreeNode(ANALYSING));
            }
            node.add(child);
        }
    }

    private static boolean above(DefaultMutableTreeNode node, Place place) {
        for (var at = node; at != null; at = (DefaultMutableTreeNode) at.getParent()) {
            if ((at.getUserObject() instanceof Row(var shown, _)) && shown.file().equals(place.file()) &&
                shown.start().equals(place.start()) &&
                shown.end().equals(place.end())) {
                return true;
            }
        }
        return false;
    }

    private void open(TreePath path) {
        if ((path != null) && (path.getLastPathComponent() instanceof DefaultMutableTreeNode node) &&
            (node.getUserObject() instanceof Row(var place, _))) {
            actions.open(place.file(), place.start(), place.end());
        }
    }

    /**
     * A place's line, without its indentation, with the place in it marked, and its file and line number after it.
     */
    private static String html(Row row) {
        var place = row.place();
        var line = place.line();
        var indent = line.length() - line.stripLeading().length();
        var start = Math.clamp(place.start().column(), indent, line.length());
        var end = (place.end().line() == place.start().line()) ? Math.clamp(place.end().column(), start, line.length()) : line.length();
        var hint = SearchPanel.hex(Theme.hint());
        var where = place.file().getFileName() + ":" + (place.start().line() + 1);
        var note = row.repeated() ? "&nbsp;&nbsp;(already above)" : "";
        var before = SearchPanel.escape(line.substring(indent, start));
        var marked = SearchPanel.escape(line.substring(start, end));
        var after = SearchPanel.escape(line.substring(end));
        var trailer = "<font color='" + hint + "'>&nbsp;&nbsp;" + SearchPanel.escape(where) + note + "</font>";
        return "<html>" + before + "<b>" + marked + "</b>" + after + trailer + "</html>";
    }

    private static final class Renderer extends DefaultTreeCellRenderer {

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
            switch (((DefaultMutableTreeNode) value).getUserObject()) {
                case Row shown -> setText(html(shown));
                case String message -> setText(message);
                case null, default -> setText("");
            }
            return this;
        }
    }

    // ---- for tests ---------------------------------------------------------------------------------------------

    /**
     * The heading, as {@code Data flow to here: amount}.
     */
    String titleText() {
        return title.getText();
    }

    /**
     * Whether no step is being worked out.
     */
    boolean idle() {
        return pending == 0;
    }

    /**
     * The rows shown, as {@code File.java:line text}, the place's text only, with a dot after a place the flow ends
     * at and {@code (above)} after one already above it; other rows as their text.
     */
    List<String> rows() {
        var rows = new ArrayList<String>();
        for (var i = 0; i < tree.getRowCount(); i++) {
            var node = (DefaultMutableTreeNode) tree.getPathForRow(i).getLastPathComponent();
            switch (node.getUserObject()) {
                case Row(var place, var repeated) -> {
                    var line = place.line();
                    var end = (place.end().line() == place.start().line()) ? place.end().column() : line.length();
                    var where = place.file().getFileName() + ":" + (place.start().line() + 1);
                    var marks = (place.leaf() ? "." : "") + (repeated ? " (above)" : "");
                    rows.add(where + " " + line.substring(place.start().column(), end) + marks);
                }
                case null, default -> rows.add(String.valueOf(node.getUserObject()));
            }
        }
        return rows;
    }

    /**
     * Expands a row, which works out its place's children the first time.
     */
    void expandRow(int row) {
        tree.expandRow(row);
    }

    JTree tree() {
        return tree;
    }
}
