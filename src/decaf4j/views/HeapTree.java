package decaf4j.views;

import com.google.common.html.HtmlEscapers;
import decaf4j.profile.HeapSnapshot;
import java.awt.Color;
import java.awt.Component;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.JPopupMenu;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.UIManager;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.event.TreeWillExpandListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;

/**
 * Objects of a heap dump as a tree: those an object refers to, those that refer to it, what it keeps in memory, or the
 * ways from it to roots. A row's children are looked up when it is opened, in the background.
 */
final class HeapTree extends JTree {

    /**
     * The most children looked up for a row.
     */
    static final int LIMIT = 200;

    /**
     * What a tree shows under an object.
     */
    enum Shows {
        FIELDS,
        REFERRERS,
        DOMINATED
    }

    /**
     * A row.
     *
     * @param label   what comes before the object: a field's name, or empty
     * @param object  the object, or -1 when it is a value of its own, or only text
     * @param type    its class, or a value's type
     * @param text    more about it: a value, or a string's text
     * @param sizes   how large it is; empty when it isn't an object
     */
    value record Row(String label, int object, String type, String text, String sizes) {
    }

    /**
     * Runs a question about the dump in the background, then its answer on the event thread.
     */
    interface Questions {

        <T> void ask(Supplier<T> question, Consumer<T> answer);
    }

    private static final Row LOADING = new Row("Looking…", -1, "", "", "");

    private final HeapSnapshot snapshot;
    private final Questions questions;
    private final Shows shows;
    private final DefaultTreeModel model = new DefaultTreeModel(new DefaultMutableTreeNode());

    HeapTree(HeapSnapshot snapshot, Questions questions, Shows shows) {
        this.snapshot = snapshot;
        this.questions = questions;
        this.shows = shows;
        setModel(model);
        setRootVisible(false);
        setShowsRootHandles(true);
        setCellRenderer(new Renderer());
        addTreeWillExpandListener(new TreeWillExpandListener() {
            @Override
            public void treeWillExpand(TreeExpansionEvent event) {
                fill((DefaultMutableTreeNode) event.getPath().getLastPathComponent());
            }

            @Override
            public void treeWillCollapse(TreeExpansionEvent event) {
            }
        });
    }

    /**
     * Calls {@code action} with an object double-clicked, or on Enter.
     */
    void onActivate(Consumer<Integer> action) {
        setToggleClickCount(0);
        addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if ((event.getClickCount() == 2) && (getPathForLocation(event.getX(), event.getY()) != null) && (object() >= 0)) {
                    action.accept(object());
                }
            }
        });
        getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke("ENTER"), "decaf4j.activate");
        getActionMap().put("decaf4j.activate", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                if (object() >= 0) {
                    action.accept(object());
                }
            }
        });
    }

    /**
     * Shows a menu on right-click, for the object of the row clicked.
     */
    void onMenu(Supplier<JPopupMenu> menu) {
        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                show(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                show(event);
            }

            private void show(MouseEvent event) {
                var path = getClosestPathForLocation(event.getX(), event.getY());
                if (!event.isPopupTrigger() || (path == null)) {
                    return;
                }
                setSelectionPath(path);
                if (object() >= 0) {
                    menu.get().show(HeapTree.this, event.getX(), event.getY());
                }
            }
        });
    }

    /**
     * The object of the row chosen, or -1.
     */
    int object() {
        var path = getSelectionPath();
        return ((path != null) && (row(path) != null)) ? row(path).object() : -1;
    }

    private static Row row(TreePath path) {
        return (Row) ((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject();
    }

    /**
     * What the tree shows, a row at a time: for tests.
     */
    List<Row> rows() {
        var rows = new ArrayList<Row>();
        for (var i = 0; i < getRowCount(); i++) {
            rows.add(row(getPathForRow(i)));
        }
        return rows;
    }

    /**
     * Shows what there is under {@code object}; for -1, what nothing but the roots keeps in memory.
     */
    void show(int object) {
        var root = new DefaultMutableTreeNode(new Row("", object, "", "", ""));
        root.add(new DefaultMutableTreeNode(LOADING));
        model.setRoot(root);
        fill(root);
    }

    /**
     * Shows the ways from an object to roots, each step under the one before, all open.
     */
    void showPaths(int object) {
        questions.ask(() -> paths(object), root -> {
            model.setRoot(root);
            for (var i = 0; i < getRowCount(); i++) {
                expandRow(i);
            }
        });
    }

    private DefaultMutableTreeNode paths(int object) {
        var root = new DefaultMutableTreeNode();
        var paths = snapshot.pathsToRoots(object, 10);
        for (var path : paths) {
            var at = root;
            for (var step : path) {
                var label = (step.field() == null) ? "" : step.field() + " of ";
                var row = row(label, step.object());
                var kind = (step.root() == null) ? row.text() : (row.text() + " — root: " + step.root()).strip();
                var node = new DefaultMutableTreeNode(new Row(row.label(), row.object(), row.type(), kind, row.sizes()));
                at.add(node);
                at = node;
            }
        }
        if (paths.isEmpty()) {
            root.add(new DefaultMutableTreeNode(new Row("No root leads to it, other than by weak references", -1, "", "", "")));
        }
        return root;
    }

    private void fill(DefaultMutableTreeNode node) {
        if ((node.getChildCount() != 1) || (((DefaultMutableTreeNode) node.getFirstChild()).getUserObject() != LOADING)) {
            return;
        }
        var object = ((Row) node.getUserObject()).object();
        questions.ask(() -> children(object), children -> {
            node.removeAllChildren();
            children.forEach(node::add);
            model.nodeStructureChanged(node);
        });
    }

    private List<DefaultMutableTreeNode> children(int object) {
        var rows = switch (shows) {
            case FIELDS -> snapshot.fields(object, LIMIT).stream()
                .map(field -> (field.object() < 0)
                    ? new Row(field.name() + " = ", -1, field.type(), field.text(), "")
                    : row(field.name() + " = ", field.object()))
                .toList();
            case REFERRERS -> snapshot.referrers(object, LIMIT).stream()
                .map(referrer -> row(referrer.field() + (referrer.weak() ? " (weak) of " : " of "), referrer.object()))
                .toList();
            case DOMINATED -> snapshot.dominated(object, LIMIT).stream()
                .map(each -> row("", each))
                .toList();
        };
        var nodes = new ArrayList<DefaultMutableTreeNode>();
        for (var row : rows) {
            var node = new DefaultMutableTreeNode(row);
            if ((row.object() >= 0) && !isLeaf(row.object())) {
                node.add(new DefaultMutableTreeNode(LOADING));
            }
            nodes.add(node);
        }
        if (rows.size() >= LIMIT) {
            nodes.add(new DefaultMutableTreeNode(new Row("Only the first " + LIMIT + " are shown", -1, "", "", "")));
        }
        if (rows.isEmpty()) {
            nodes.add(new DefaultMutableTreeNode(new Row("Nothing", -1, "", "", "")));
        }
        return nodes;
    }

    private boolean isLeaf(int object) {
        return switch (shows) {
            case FIELDS -> snapshot.fields(object, 1).isEmpty();
            case REFERRERS -> (snapshot.root(object) != null) && snapshot.referrers(object, 1).isEmpty();
            case DOMINATED -> snapshot.dominated(object, 1).isEmpty();
        };
    }

    private Row row(String label, int object) {
        var sizes = Sizes.bytes(snapshot.retained(object));
        if (shows == Shows.DOMINATED) {
            sizes = Sizes.percent(snapshot.retained(object), snapshot.reachableBytes()) + ", " + sizes;
        } else {
            sizes = Sizes.bytes(snapshot.shallow(object)) + ", keeps " + sizes;
        }
        return new Row(label, object, typeText(snapshot, object), textOf(snapshot, object), sizes);
    }

    /**
     * An object's class as the profiler names it: a class's object by the class it stands for.
     */
    static String typeText(HeapSnapshot snapshot, int object) {
        var named = snapshot.classNamedBy(object);
        return (named == null) ? snapshot.className(object) : "class " + named;
    }

    /**
     * What an object is, beyond its class; empty for a class, whose name says it.
     */
    static String textOf(HeapSnapshot snapshot, int object) {
        if (snapshot.classNamedBy(object) != null) {
            return "";
        }
        var text = snapshot.describe(object).replace('\n', ' ');
        return (text.length() > 120) ? text.substring(0, 120) + "…" : text;
    }

    /**
     * Draws a row with its parts told apart: the field, the class, what is in it, and in a fainter colour its size.
     */
    private static final class Renderer extends DefaultTreeCellRenderer {

        private Renderer() {
            setLeafIcon(null);
            setOpenIcon(null);
            setClosedIcon(null);
        }

        @Override
        public Component getTreeCellRendererComponent(JTree tree,
                                                      Object value,
                                                      boolean selected,
                                                      boolean expanded,
                                                      boolean leaf,
                                                      int row,
                                                      boolean focused) {
            super.getTreeCellRendererComponent(tree, "", selected, expanded, leaf, row, focused);
            if (((DefaultMutableTreeNode) value).getUserObject() instanceof Row(var label, var object, var type, var text, var sizes)) {
                var escaper = HtmlEscapers.htmlEscaper();
                var faint = selected ? getForeground() : UIManager.getColor("Label.disabledForeground");
                var html = new StringBuilder("<html><nobr>").append(escaper.escape(label));
                if (object >= 0) {
                    html.append("<b>").append(escaper.escape(type)).append("</b> ");
                }
                html.append(escaper.escape(text));
                if (!sizes.isEmpty()) {
                    html.append("&nbsp;&nbsp;<font color='").append(hex(faint)).append("'>").append(sizes).append("</font>");
                }
                setText(html.append("</nobr></html>").toString());
            }
            return this;
        }

        private static String hex(Color color) {
            return String.format("#%06x", color.getRGB() & 0xFFFFFF);
        }
    }
}
