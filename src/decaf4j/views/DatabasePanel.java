package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.controllers.DatabaseController;
import decaf4j.controllers.DatabaseController.Failed;
import decaf4j.controllers.DatabaseController.Got;
import decaf4j.database.ConnectionProfile;
import decaf4j.database.DatabaseKind;
import decaf4j.database.DatabaseObjects.Column;
import decaf4j.database.DatabaseObjects.ForeignKey;
import decaf4j.database.DatabaseObjects.Index;
import decaf4j.database.DatabaseObjects.Routine;
import decaf4j.database.DatabaseObjects.Table;
import decaf4j.database.DatabaseObjects.TableDetails;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.event.TreeWillExpandListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;

/**
 * The Database tool window, as IntelliJ IDEA's and DbVisualizer's: the project's connections, and under each, read as
 * they are opened, its schemas, their tables, views and routines, and each table's columns (its key's marked), indexes
 * and foreign keys. A filter narrows the tables shown. Double-click a table to see its rows; its menu also shows its
 * DDL, writes SELECT, INSERT, UPDATE or DELETE statements for it in a console, and copies its name.
 */
final class DatabasePanel extends JPanel {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    /**
     * What the panel's commands do, done by the database tool.
     */
    interface Actions {

        void addConnection(DatabaseKind kind);

        /**
         * Opens the connections dialog at a profile, or at none.
         */
        void editConnections(String profileId);

        void connect(String profileId);

        void disconnect(String profileId);

        void newConsole(String profileId, String schema);

        void openData(String profileId, Table table);

        void showDdl(String profileId, Table table);

        /**
         * Puts a statement for a table in a console: {@code verb} is SELECT, INSERT, UPDATE or DELETE.
         */
        void generate(String profileId, Table table, String verb);
    }

    /**
     * What a node of the tree is. Records, so the nodes say what to read and do.
     */
    sealed interface Item {
    }

    value record ProfileItem(String profileId, String name, boolean connected) implements Item {
    }

    value record SchemaItem(String profileId, String schema) implements Item {
    }

    /**
     * A folder of a schema's tables, views or routines, with all it holds, which the filter narrows.
     */
    value record GroupItem(String profileId, String schema, String label, List<Item> all) implements Item {
    }

    value record TableItem(String profileId, Table table) implements Item {
    }

    value record ColumnItem(Column column, boolean key) implements Item {
    }

    value record IndexItem(Index index) implements Item {
    }

    value record ForeignKeyItem(ForeignKey key) implements Item {
    }

    value record RoutineItem(Routine routine) implements Item {
    }

    /**
     * A line that is not a thing in the database: "Loading…", or why reading failed.
     */
    value record NoteItem(String text, boolean failed) implements Item {
    }

    private static final String LOADING = "Loading…";

    private final DatabaseController controller;
    private final Actions actions;
    private final DefaultMutableTreeNode root = new DefaultMutableTreeNode();
    private final DefaultTreeModel model = new DefaultTreeModel(root);
    private final JTree tree = new JTree(model);
    private final JTextField filter = new JTextField();

    DatabasePanel(DatabaseController controller, Actions actions, Runnable hide) {
        super(new BorderLayout());
        this.controller = controller;
        this.actions = actions;
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.setToggleClickCount(0);
        tree.setCellRenderer(new Renderer());
        tree.addTreeWillExpandListener(new TreeWillExpandListener() {
            @Override
            public void treeWillExpand(TreeExpansionEvent event) {
                load((DefaultMutableTreeNode) event.getPath().getLastPathComponent());
            }

            @Override
            public void treeWillCollapse(TreeExpansionEvent event) {
                // Kept as read.
            }
        });
        tree.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                popup(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                popup(event);
            }

            @Override
            public void mouseClicked(MouseEvent event) {
                if ((event.getClickCount() == 2) && SwingUtilities.isLeftMouseButton(event)) {
                    var path = tree.getPathForLocation(event.getX(), event.getY());
                    if (path != null) {
                        activate((DefaultMutableTreeNode) path.getLastPathComponent());
                    }
                }
            }
        });
        tree.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "decaf4j.activate");
        tree.getActionMap().put("decaf4j.activate", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                var node = selectedNode();
                if (node != null) {
                    activate(node);
                }
            }
        });

        var bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2));
        var add = toolButton(Icons.ADD, "New connection");
        add.addActionListener(_ -> {
            var menu = new JPopupMenu();
            for (var kind : DatabaseKind.choices()) {
                var item = new JMenuItem(kind.label());
                item.addActionListener(_ -> actions.addConnection(kind));
                menu.add(item);
            }
            menu.show(add, 0, add.getHeight());
        });
        var edit = toolButton(Icons.SETTINGS, "Connection settings");
        edit.addActionListener(_ -> actions.editConnections(selectedProfileId()));
        var connect = toolButton(Icons.POWER, "Connect or disconnect");
        connect.addActionListener(_ -> {
            var id = selectedProfileId();
            if (id != null) {
                if (controller.isConnected(id)) {
                    actions.disconnect(id);
                } else {
                    actions.connect(id);
                }
            }
        });
        var refresh = toolButton(Icons.REFRESH, "Read the database again");
        refresh.addActionListener(_ -> refreshSelected());
        var console = toolButton(Icons.CONSOLE, "New SQL console on the connection");
        console.addActionListener(_ -> {
            var id = selectedProfileId();
            if (id != null) {
                actions.newConsole(id, selectedSchema());
            }
        });
        bar.add(add);
        bar.add(edit);
        bar.add(connect);
        bar.add(refresh);
        bar.add(console);
        var title = new JLabel("Database");
        title.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 0));
        var hideButton = toolButton(Icons.CLOSE, "Hide");
        Keymap.tooltip(hideButton, IdeAction.HIDE_TOOL_WINDOW, "Hide", "");
        hideButton.addActionListener(_ -> hide.run());
        var header = new JPanel(new BorderLayout());
        header.add(title, BorderLayout.WEST);
        header.add(bar, BorderLayout.CENTER);
        header.add(hideButton, BorderLayout.EAST);
        filter.putClientProperty("JTextField.placeholderText", "Filter tables");
        filter.putClientProperty(FlatClientProperties.TEXT_FIELD_SHOW_CLEAR_BUTTON, true);
        filter.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                applyFilter();
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                applyFilter();
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                applyFilter();
            }
        });
        var top = new JPanel(new BorderLayout());
        top.add(header, BorderLayout.NORTH);
        top.add(filter, BorderLayout.SOUTH);
        var scroll = new JScrollPane(tree);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        add(top, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
    }

    private static JButton toolButton(Icon icon, String tip) {
        var button = new JButton(icon);
        button.setToolTipText(tip);
        button.setFocusable(false);
        button.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
        return button;
    }

    JTree tree() {
        return tree;
    }

    JTextField filter() {
        return filter;
    }

    /**
     * Shows the project's connections; a connection that stays keeps what was read under it, and is marked connected or
     * not.
     */
    void setProfiles(List<ConnectionProfile> profiles) {
        var kept = new ArrayList<DefaultMutableTreeNode>();
        for (var profile : profiles) {
            var item = new ProfileItem(profile.id(), profile.displayName(), controller.isConnected(profile.id()));
            var existing = profileNode(profile.id());
            if (existing == null) {
                existing = new DefaultMutableTreeNode(item);
                existing.add(loading());
            } else {
                existing.setUserObject(item);
            }
            kept.add(existing);
        }
        var expanded = expandedPaths();
        root.removeAllChildren();
        for (var node : kept) {
            root.add(node);
        }
        if (profiles.isEmpty()) {
            root.add(new DefaultMutableTreeNode(new NoteItem("No connections: add one with +", false)));
        }
        model.nodeStructureChanged(root);
        for (var path : expanded) {
            tree.expandPath(path);
        }
    }

    /**
     * Marks a connection connected or not; when it disconnected, what was read is let go, to be read again.
     */
    void connectionChanged(String profileId, boolean connected) {
        var node = profileNode(profileId);
        if (node == null) {
            return;
        }
        if (node.getUserObject() instanceof ProfileItem item) {
            node.setUserObject(new ProfileItem(item.profileId(), item.name(), connected));
        }
        if (!connected) {
            tree.collapsePath(new TreePath(node.getPath()));
            node.removeAllChildren();
            node.add(loading());
            model.nodeStructureChanged(node);
        } else {
            model.nodeChanged(node);
        }
    }

    /**
     * Reads a connection's schemas again, as after a statement changed them.
     */
    void refresh(String profileId) {
        var node = profileNode(profileId);
        if (node == null) {
            return;
        }
        controller.forgetCatalog(profileId);
        var expanded = tree.isExpanded(new TreePath(node.getPath()));
        node.removeAllChildren();
        node.add(loading());
        model.nodeStructureChanged(node);
        if (expanded) {
            load(node);
            tree.expandPath(new TreePath(node.getPath()));
        }
    }

    private void refreshSelected() {
        var node = selectedNode();
        if (node == null) {
            return;
        }
        if ((node.getUserObject() instanceof ProfileItem) || (node.getUserObject() instanceof SchemaItem)) {
            controller.forgetCatalog(selectedProfileId());
            node.removeAllChildren();
            node.add(loading());
            model.nodeStructureChanged(node);
            load(node);
            tree.expandPath(new TreePath(node.getPath()));
        } else if (selectedProfileId() != null) {
            refresh(selectedProfileId());
        }
    }

    private DefaultMutableTreeNode profileNode(String profileId) {
        for (var i = 0; i < root.getChildCount(); i++) {
            var child = (DefaultMutableTreeNode) root.getChildAt(i);
            if ((child.getUserObject() instanceof ProfileItem item) && item.profileId().equals(profileId)) {
                return child;
            }
        }
        return null;
    }

    private List<TreePath> expandedPaths() {
        var paths = new ArrayList<TreePath>();
        var expanded = tree.getExpandedDescendants(new TreePath(root));
        if (expanded != null) {
            while (expanded.hasMoreElements()) {
                paths.add(expanded.nextElement());
            }
        }
        return paths;
    }

    private static DefaultMutableTreeNode loading() {
        return new DefaultMutableTreeNode(new NoteItem(LOADING, false));
    }

    private static boolean isUnread(DefaultMutableTreeNode node) {
        return (node.getChildCount() == 1) &&
            (((DefaultMutableTreeNode) node.getChildAt(0)).getUserObject() instanceof NoteItem(var text, _)) &&
            text.equals(LOADING);
    }

    /**
     * Reads what is under a node when it is first opened.
     */
    void load(DefaultMutableTreeNode node) {
        if (!isUnread(node)) {
            return;
        }
        switch (node.getUserObject()) {
            case ProfileItem item -> controller.schemas(item.profileId(), answer -> later(() -> {
                switch (answer) {
                    case Got<List<String>>(var schemas) -> {
                        var children = new ArrayList<DefaultMutableTreeNode>();
                        var shown = schemas.stream().filter(each -> !isSystem(item.profileId(), each)).toList();
                        for (var schema : shown) {
                            var child = new DefaultMutableTreeNode(new SchemaItem(item.profileId(), schema));
                            child.add(loading());
                            children.add(child);
                        }
                        if (schemas.isEmpty()) {
                            // A database without schemas: its tables go under the connection.
                            var child = new DefaultMutableTreeNode(new SchemaItem(item.profileId(), ""));
                            child.add(loading());
                            children.add(child);
                        }
                        var system = schemas.stream().filter(each -> isSystem(item.profileId(), each)).toList();
                        if (!system.isEmpty()) {
                            var folder = new DefaultMutableTreeNode(new NoteItem("System schemas", false));
                            for (var schema : system) {
                                var child = new DefaultMutableTreeNode(new SchemaItem(item.profileId(), schema));
                                child.add(loading());
                                folder.add(child);
                            }
                            children.add(folder);
                        }
                        replaceChildren(node, children);
                        markConnected(node, true);
                        if (children.size() == 1) {
                            tree.expandPath(new TreePath(children.getFirst().getPath()));
                        } else {
                            expandCurrentSchema(item.profileId(), children);
                        }
                    }
                    case Failed<List<String>>(var message) -> failed(node, message);
                }
            }));
            case SchemaItem item -> loadSchema(node, item);
            case TableItem item -> controller.details(item.profileId(), item.table(), answer -> later(() -> {
                switch (answer) {
                    case Got<TableDetails>(var details) -> replaceChildren(node, detailNodes(details));
                    case Failed<TableDetails>(var message) -> failed(node, message);
                }
            }));
            default -> {
                // Nothing to read.
            }
        }
    }

    private void markConnected(DefaultMutableTreeNode node, boolean connected) {
        if (node.getUserObject() instanceof ProfileItem item) {
            node.setUserObject(new ProfileItem(item.profileId(), item.name(), connected));
            model.nodeChanged(node);
        }
    }

    private void expandCurrentSchema(String profileId, List<DefaultMutableTreeNode> children) {
        var current = controller.currentSchema(profileId);
        for (var child : children) {
            if ((child.getUserObject() instanceof SchemaItem schema) && schema.schema().equalsIgnoreCase(current)) {
                tree.expandPath(new TreePath(child.getPath()));
                tree.scrollPathToVisible(new TreePath(child.getPath()));
            }
        }
    }

    private boolean isSystem(String profileId, String schema) {
        var session = controller.session(profileId);
        return (session != null) && session.dialect().isSystemSchema(schema);
    }

    private void loadSchema(DefaultMutableTreeNode node, SchemaItem item) {
        var profileId = item.profileId();
        controller.tables(profileId, item.schema(), tables -> controller.routines(profileId, item.schema(), routines -> later(() -> {
            if (tables instanceof Failed<List<Table>>(var message)) {
                failed(node, message);
                return;
            }
            var all = (tables instanceof Got<List<Table>>(var value)) ? value : List.<Table>of();
            var tableItems = new ArrayList<Item>();
            var viewItems = new ArrayList<Item>();
            for (var table : all) {
                (table.isView() ? viewItems : tableItems).add(new TableItem(item.profileId(), table));
            }
            var routineItems = new ArrayList<Item>();
            if (routines instanceof Got<List<Routine>>(var value)) {
                for (var routine : value) {
                    routineItems.add(new RoutineItem(routine));
                }
            }
            var children = new ArrayList<DefaultMutableTreeNode>();
            children.add(group(new GroupItem(item.profileId(), item.schema(), "tables", tableItems)));
            if (!viewItems.isEmpty()) {
                children.add(group(new GroupItem(item.profileId(), item.schema(), "views", viewItems)));
            }
            if (!routineItems.isEmpty()) {
                children.add(group(new GroupItem(item.profileId(), item.schema(), "routines", routineItems)));
            }
            replaceChildren(node, children);
            tree.expandPath(new TreePath(children.getFirst().getPath()));
        })));
    }

    private DefaultMutableTreeNode group(GroupItem item) {
        var node = new DefaultMutableTreeNode(item);
        fillGroup(node, item);
        return node;
    }

    private void fillGroup(DefaultMutableTreeNode node, GroupItem item) {
        node.removeAllChildren();
        var text = filter.getText().strip().toLowerCase(Locale.ROOT);
        for (var child : item.all()) {
            if (text.isEmpty() || name(child).toLowerCase(Locale.ROOT).contains(text)) {
                var childNode = new DefaultMutableTreeNode(child);
                if (child instanceof TableItem) {
                    childNode.add(loading());
                }
                node.add(childNode);
            }
        }
    }

    private static String name(Item item) {
        return switch (item) {
            case TableItem table -> table.table().name();
            case RoutineItem routine -> routine.routine().name();
            default -> "";
        };
    }

    private void applyFilter() {
        var groups = new ArrayList<DefaultMutableTreeNode>();
        collectGroups(root, groups);
        for (var node : groups) {
            fillGroup(node, (GroupItem) node.getUserObject());
            model.nodeStructureChanged(node);
            if (!filter.getText().isBlank()) {
                tree.expandPath(new TreePath(node.getPath()));
            }
        }
    }

    private static void collectGroups(DefaultMutableTreeNode node, List<DefaultMutableTreeNode> groups) {
        for (var i = 0; i < node.getChildCount(); i++) {
            var child = (DefaultMutableTreeNode) node.getChildAt(i);
            if (child.getUserObject() instanceof GroupItem) {
                groups.add(child);
            } else {
                collectGroups(child, groups);
            }
        }
    }

    private static List<DefaultMutableTreeNode> detailNodes(TableDetails details) {
        var key = details.primaryKey();
        var nodes = new ArrayList<DefaultMutableTreeNode>();
        for (var column : details.columns()) {
            nodes.add(new DefaultMutableTreeNode(new ColumnItem(column, key.contains(column.name()))));
        }
        if (!details.indexes().isEmpty()) {
            var folder = new DefaultMutableTreeNode(new NoteItem("indexes", false));
            for (var index : details.indexes()) {
                folder.add(new DefaultMutableTreeNode(new IndexItem(index)));
            }
            nodes.add(folder);
        }
        if (!details.foreignKeys().isEmpty()) {
            var folder = new DefaultMutableTreeNode(new NoteItem("foreign keys", false));
            for (var foreignKey : details.foreignKeys()) {
                folder.add(new DefaultMutableTreeNode(new ForeignKeyItem(foreignKey)));
            }
            nodes.add(folder);
        }
        return nodes;
    }

    private void replaceChildren(DefaultMutableTreeNode node, List<DefaultMutableTreeNode> children) {
        node.removeAllChildren();
        for (var child : children) {
            node.add(child);
        }
        if (children.isEmpty()) {
            node.add(new DefaultMutableTreeNode(new NoteItem("empty", false)));
        }
        model.nodeStructureChanged(node);
        tree.expandPath(new TreePath(node.getPath()));
    }

    private void failed(DefaultMutableTreeNode node, String message) {
        node.removeAllChildren();
        node.add(new DefaultMutableTreeNode(new NoteItem(message, true)));
        model.nodeStructureChanged(node);
    }

    private static void later(Runnable action) {
        SwingUtilities.invokeLater(action);
    }

    private DefaultMutableTreeNode selectedNode() {
        var path = tree.getSelectionPath();
        return (path == null) ? null : (DefaultMutableTreeNode) path.getLastPathComponent();
    }

    /**
     * The connection the chosen node is under, or null.
     */
    String selectedProfileId() {
        var node = selectedNode();
        while (node != null) {
            if (node.getUserObject() instanceof ProfileItem item) {
                return item.profileId();
            }
            node = (DefaultMutableTreeNode) node.getParent();
        }
        return null;
    }

    private String selectedSchema() {
        var node = selectedNode();
        while (node != null) {
            switch (node.getUserObject()) {
                case SchemaItem item -> {
                    return item.schema();
                }
                case TableItem item -> {
                    return item.table().schema();
                }
                case GroupItem item -> {
                    return item.schema();
                }
                default -> node = (DefaultMutableTreeNode) node.getParent();
            }
        }
        return "";
    }

    private void activate(DefaultMutableTreeNode node) {
        switch (node.getUserObject()) {
            case TableItem item -> actions.openData(item.profileId(), item.table());
            case ProfileItem item -> {
                if (!controller.isConnected(item.profileId())) {
                    tree.expandPath(new TreePath(node.getPath()));
                } else {
                    actions.newConsole(item.profileId(), "");
                }
            }
            default -> {
                var path = new TreePath(node.getPath());
                if (tree.isExpanded(path)) {
                    tree.collapsePath(path);
                } else {
                    tree.expandPath(path);
                }
            }
        }
    }

    private void popup(MouseEvent event) {
        if (!event.isPopupTrigger()) {
            return;
        }
        var path = tree.getPathForLocation(event.getX(), event.getY());
        if (path == null) {
            var menu = new JPopupMenu();
            menu.add(addMenu());
            menu.show(tree, event.getX(), event.getY());
            return;
        }
        tree.setSelectionPath(path);
        var node = (DefaultMutableTreeNode) path.getLastPathComponent();
        var menu = menu(node);
        if (menu.getComponentCount() > 0) {
            menu.show(tree, event.getX(), event.getY());
        }
    }

    private JMenu addMenu() {
        var add = new JMenu("New Connection");
        for (var kind : DatabaseKind.choices()) {
            add.add(item(kind.label(), () -> actions.addConnection(kind)));
        }
        return add;
    }

    /**
     * The menu of a node: what can be done to the thing it is.
     */
    JPopupMenu menu(DefaultMutableTreeNode node) {
        var menu = new JPopupMenu();
        switch (node.getUserObject()) {
            case ProfileItem item -> {
                if (controller.isConnected(item.profileId())) {
                    menu.add(item("Disconnect", () -> actions.disconnect(item.profileId())));
                } else {
                    menu.add(item("Connect", () -> actions.connect(item.profileId())));
                }
                menu.add(item("New Console", () -> actions.newConsole(item.profileId(), "")));
                menu.add(item("Refresh", () -> refresh(item.profileId())));
                menu.addSeparator();
                menu.add(item("Connection Settings…", () -> actions.editConnections(item.profileId())));
                menu.add(addMenu());
            }
            case SchemaItem item -> {
                menu.add(item("New Console Here", () -> actions.newConsole(item.profileId(), item.schema())));
                menu.add(item("Refresh", this::refreshSelected));
                menu.add(item("Copy Name", () -> copy(item.schema())));
            }
            case TableItem item -> {
                menu.add(item("Open Data", () -> actions.openData(item.profileId(), item.table())));
                menu.add(item("Show DDL", () -> actions.showDdl(item.profileId(), item.table())));
                var generate = new JMenu("SQL Scripts");
                for (var verb : List.of("SELECT", "INSERT", "UPDATE", "DELETE")) {
                    generate.add(item(verb + " Statement", () -> actions.generate(item.profileId(), item.table(), verb)));
                }
                menu.add(generate);
                menu.addSeparator();
                menu.add(item("Copy Name", () -> copy(item.table().name())));
                menu.add(item("Copy Qualified Name", () -> copy(qualified(item.table()))));
                menu.add(item("Refresh", () -> {
                    node.removeAllChildren();
                    node.add(loading());
                    model.nodeStructureChanged(node);
                    load(node);
                }));
            }
            case ColumnItem item -> menu.add(item("Copy Name", () -> copy(item.column().name())));
            case RoutineItem item -> menu.add(item("Copy Name", () -> copy(item.routine().name())));
            case IndexItem item -> menu.add(item("Copy Name", () -> copy(item.index().name())));
            case ForeignKeyItem item -> menu.add(item("Copy Name", () -> copy(item.key().name())));
            case GroupItem _, NoteItem _ -> {
                // Nothing to do to a folder or a note.
            }
            default -> {
                // The invisible root.
            }
        }
        return menu;
    }

    private static String qualified(Table table) {
        return table.schema().isBlank() ? table.name() : table.schema() + "." + table.name();
    }

    private static JMenuItem item(String text, Runnable action) {
        var item = new JMenuItem(text);
        item.addActionListener(_ -> action.run());
        return item;
    }

    private static void copy(String text) {
        var selection = new StringSelection(text);
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(selection, selection);
    }

    /**
     * Finds the first node whose text is {@code text}, for tests.
     */
    DefaultMutableTreeNode find(String text) {
        var found = new DefaultMutableTreeNode[1];
        visit(root, node -> {
            if ((found[0] == null) && (node.getUserObject() instanceof Item item) && label(item).equals(text)) {
                found[0] = node;
            }
        });
        return found[0];
    }

    private static void visit(DefaultMutableTreeNode node, Consumer<DefaultMutableTreeNode> action) {
        action.accept(node);
        for (var i = 0; i < node.getChildCount(); i++) {
            visit((DefaultMutableTreeNode) node.getChildAt(i), action);
        }
    }

    /**
     * The text a node shows.
     */
    static String label(Item item) {
        return switch (item) {
            case ProfileItem profile -> profile.name();
            case SchemaItem schema -> schema.schema().isEmpty() ? "(default)" : schema.schema();
            case GroupItem group -> group.label();
            case TableItem table -> table.table().name();
            case ColumnItem column -> column.column().name();
            case IndexItem index -> index.index().name();
            case ForeignKeyItem key -> key.key().name();
            case RoutineItem routine -> routine.routine().name();
            case NoteItem note -> note.text();
        };
    }

    /**
     * What a node shows after its name, fainter: a count, a type, what an index or key covers.
     */
    static String detail(Item item) {
        return switch (item) {
            case GroupItem group -> String.valueOf(group.all().size());
            case TableItem table -> table.table().comment().isBlank() ? "" : table.table().comment();
            case ColumnItem column -> column.column().typeText() + (column.column().nullable() ? "" : " not null");
            case IndexItem index -> (index.index().unique() ? "unique " : "") + "(" + String.join(", ", index.index().columns()) + ")";
            case ForeignKeyItem key -> "(" + String.join(", ", key.key().columns()) + ") → " + key.key().targetTable()
                + "(" + String.join(", ", key.key().targetColumns()) + ")";
            case RoutineItem routine -> routine.routine().function() ? "function" : "procedure";
            case ProfileItem _, SchemaItem _, NoteItem _ -> "";
        };
    }

    /**
     * Identity class: a Swing renderer, reused for every cell.
     */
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
            if (!((value instanceof DefaultMutableTreeNode node) && (node.getUserObject() instanceof Item item))) {
                return this;
            }
            var detail = detail(item);
            var name = HTML.escape(label(item));
            var hint = String.format("#%06X", Theme.hint().getRGB() & 0xFFFFFF);
            var described = "<html>" + name + " <font color='" + hint + "'>" + HTML.escape(detail) + "</font></html>";
            setText(detail.isEmpty() ? label(item) : described);
            setIcon(switch (item) {
                case ProfileItem profile when profile.connected() -> Icons.DB_CONNECTED;
                case ProfileItem _ -> Icons.DB_CONNECTION;
                case SchemaItem _ -> Icons.DB_SCHEMA;
                case GroupItem _ -> Icons.FOLDER;
                case TableItem table -> table.table().isView() ? Icons.DB_VIEW : Icons.DB_TABLE;
                case ColumnItem column -> column.key() ? Icons.DB_KEY : Icons.DB_COLUMN;
                case IndexItem _ -> Icons.DB_INDEX;
                case ForeignKeyItem _ -> Icons.DB_FOREIGN_KEY;
                case RoutineItem _ -> Icons.DB_ROUTINE;
                case NoteItem note -> note.text().equals(LOADING) ? null : Icons.FOLDER;
            });
            if ((item instanceof NoteItem note) && note.failed()) {
                setForeground(Theme.problem());
                setIcon(null);
            } else if ((item instanceof NoteItem note) && note.text().equals(LOADING)) {
                setForeground(Theme.hint());
            }
            return this;
        }
    }

    /**
     * The tree's whole text, indented, for tests.
     */
    String outline() {
        var text = new StringBuilder();
        outline(root, -1, text);
        return text.toString();
    }

    private static void outline(DefaultMutableTreeNode node, int depth, StringBuilder text) {
        if ((depth >= 0) && (node.getUserObject() instanceof Item item)) {
            text.append("  ".repeat(depth)).append(label(item));
            var detail = detail(item);
            if (!detail.isEmpty()) {
                text.append(" [").append(detail).append("]");
            }
            text.append('\n');
        }
        for (var i = 0; i < node.getChildCount(); i++) {
            outline((DefaultMutableTreeNode) node.getChildAt(i), depth + 1, text);
        }
    }
}
