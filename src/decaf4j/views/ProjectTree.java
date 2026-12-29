package decaf4j.views;

import com.google.common.collect.MultimapBuilder;
import decaf4j.models.Library;
import decaf4j.models.ProjectFiles;
import decaf4j.navigation.LibraryIndex;
import java.awt.Color;
import java.awt.Component;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.AbstractAction;
import javax.swing.JPopupMenu;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.event.TreeExpansionListener;
import javax.swing.event.TreeWillExpandListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;

/**
 * The project's files, read lazily: a folder's children are listed when it is first expanded. Below them, "External
 * Libraries" lists the JDK and, when the project has a Maven or Gradle build, its libraries, each with its packages
 * and types as its sources jar has them; its label says when they are being imported, or were not. Double-click or Enter opens a
 * file, or a library type's source. A file's name is drawn in the colour of its git status, as is an ignored folder's.
 */
public final class ProjectTree extends JTree {

    private static final String PLACEHOLDER = "…";
    private static final Comparator<Path> FOLDERS_FIRST = Comparator
        .comparing((Path path) -> !Files.isDirectory(path))
        .thenComparing(path -> path.getFileName().toString().toLowerCase(Locale.ROOT));

    private value record FileNode(Path path, boolean directory) {

        @Override
        public String toString() {
            var name = path.getFileName();
            return (name == null) ? path.toString() : name.toString();
        }
    }

    /**
     * The "External Libraries" node; {@code status} says how their import stands, or is null once they are imported.
     */
    private value record LibrariesNode(int count, String status) {

        @Override
        public String toString() {
            if (status == null) {
                return "External Libraries (" + count + ")";
            }
            if (count == 0) {
                return "External Libraries (" + status + ")";
            }
            return "External Libraries (" + count + ", " + status + ")";
        }
    }

    /**
     * A library, or the JDK, with the label it shows.
     */
    private value record LibraryNode(String label, Library library) {

        @Override
        public String toString() {
            return label;
        }
    }

    private value record PackageNode(String name) {

        @Override
        public String toString() {
            return name.isEmpty() ? "(default package)" : name;
        }
    }

    private value record TypeNode(LibraryIndex.Type type) {

        @Override
        public String toString() {
            var entry = type.entry();
            return entry.substring(entry.lastIndexOf('/') + 1);
        }
    }

    private final DefaultTreeModel model;
    private final DefaultMutableTreeNode root = new DefaultMutableTreeNode("decaf4j", true);
    private DefaultMutableTreeNode projectNode;
    private DefaultMutableTreeNode librariesNode;
    private LibraryIndex libraries = LibraryIndex.empty();

    /**
     * The git status of the project's files, which colours their names.
     */
    private FileStatuses statuses = FileStatuses.NONE;

    private Function<Path, JPopupMenu> menuMaker = _ -> null;

    /**
     * Whether the folders that were open are being opened again, when no others open along with them.
     */
    private boolean restoring;

    ProjectTree(Consumer<Path> opener, Consumer<LibraryIndex.Type> libraryOpener) {
        super(new DefaultTreeModel(new DefaultMutableTreeNode("No folder open"), true));
        model = (DefaultTreeModel) getModel();
        setShowsRootHandles(true);
        setCellRenderer(new StatusRenderer());
        addTreeWillExpandListener(new TreeWillExpandListener() {
            @Override
            public void treeWillExpand(TreeExpansionEvent event) {
                load((DefaultMutableTreeNode) event.getPath().getLastPathComponent());
            }

            @Override
            public void treeWillCollapse(TreeExpansionEvent event) {
                // Nothing to do: children stay loaded.
            }
        });
        addTreeExpansionListener(new TreeExpansionListener() {
            @Override
            public void treeExpanded(TreeExpansionEvent event) {
                openOnlyFolder((DefaultMutableTreeNode) event.getPath().getLastPathComponent());
            }

            @Override
            public void treeCollapsed(TreeExpansionEvent event) {
                // Nothing to do: the folders inside close with it.
            }
        });
        addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2) {
                    open(getPathForLocation(event.getX(), event.getY()), opener, libraryOpener);
                }
            }
        });
        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                showMenu(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                showMenu(event);
            }
        });
        getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "openFile");
        getActionMap().put("openFile", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                open(getSelectionPath(), opener, libraryOpener);
            }
        });
    }

    /**
     * What makes the menu for a file or folder of the project; it gives null for none.
     */
    void onMenu(Function<Path, JPopupMenu> maker) {
        menuMaker = maker;
    }

    private void showMenu(MouseEvent event) {
        var path = event.isPopupTrigger() ? getClosestPathForLocation(event.getX(), event.getY()) : null;
        if (path == null) {
            return;
        }
        setSelectionPath(path);
        if ((path.getLastPathComponent() instanceof DefaultMutableTreeNode node) && (node.getUserObject() instanceof FileNode file)) {
            var menu = menuMaker.apply(file.path());
            if ((menu != null) && (menu.getComponentCount() > 0)) {
                menu.show(this, event.getX(), event.getY());
            }
        }
    }

    /**
     * The folder selected in the tree, or null when a file, something else or nothing is.
     */
    Path selectedFolder() {
        var selection = getSelectionPath();
        if ((selection != null) &&
            (selection.getLastPathComponent() instanceof DefaultMutableTreeNode node) &&
            (node.getUserObject() instanceof FileNode file) &&
            file.directory()) {
            return file.path();
        }
        return null;
    }

    /**
     * Colours the files' names by their git status from now on.
     */
    void setFileStatuses(FileStatuses fileStatuses) {
        statuses = fileStatuses;
        repaint();
    }

    /**
     * The colour a file's name is drawn in, for tests: its status's, or null for the tree's own.
     */
    Color statusColor(Path file) {
        return statuses.color(file);
    }

    void setRoot(Path folder) {
        projectNode = node(folder);
        load(projectNode);
        rebuildRoot();
        expandPath(new TreePath(projectNode.getPath()));
    }

    /**
     * Lists the JDK and a build's libraries under "External Libraries", whose label adds {@code status} (such as
     * "importing…") unless it is null. {@code tool} names the build tool in each library's label; it is null when the
     * project has no build, and then the node lists only the JDK, or is removed when there is none.
     */
    void setLibraries(String tool, LibraryIndex index, String status, List<Library> custom) {
        var listed = new ArrayList<Library>();
        if (index.jdk() != null) {
            listed.add(index.jdk());
        }
        listed.addAll(index.libraries());
        var heading = new LibrariesNode(listed.size(), status);
        var shown = (tool != null) || (index.jdk() != null) || !index.libraries().isEmpty();
        if (shown && (librariesNode != null) && (index == libraries)) {
            // Only the import's state changed: relabel, keeping the libraries that are open open.
            librariesNode.setUserObject(heading);
            model.nodeChanged(librariesNode);
            return;
        }
        libraries = index;
        librariesNode = null;
        if (shown) {
            librariesNode = new DefaultMutableTreeNode(heading, !listed.isEmpty());
            for (var library : listed) {
                var label = libraryLabel(custom.contains(library) ? null : tool, index, library);
                var node = new DefaultMutableTreeNode(new LibraryNode(label, library), true);
                node.add(new DefaultMutableTreeNode(PLACEHOLDER, false));
                librariesNode.add(node);
            }
        }
        if (projectNode != null) {
            var expanded = getExpandedDescendants(new TreePath(projectNode.getPath()));
            rebuildRoot();
            restoring = true;
            try {
                while ((expanded != null) && expanded.hasMoreElements()) {
                    expandPath(expanded.nextElement());
                }
            } finally {
                restoring = false;
            }
        }
    }

    /**
     * The label of the "External Libraries" node, or null when there is none, for tests.
     */
    String librariesHeading() {
        return (librariesNode == null) ? null : librariesNode.toString();
    }

    /**
     * The labels of the libraries listed under "External Libraries", for tests.
     */
    List<String> libraryLabels() {
        var labels = new ArrayList<String>();
        if (librariesNode != null) {
            for (var i = 0; i < librariesNode.getChildCount(); i++) {
                labels.add(librariesNode.getChildAt(i).toString());
            }
        }
        return labels;
    }

    /**
     * The labels a library's node shows when expanded: its packages, each followed by its types indented, for tests.
     */
    List<String> libraryContents(int index) {
        var node = (DefaultMutableTreeNode) librariesNode.getChildAt(index);
        load(node);
        var labels = new ArrayList<String>();
        for (var i = 0; i < node.getChildCount(); i++) {
            var pkg = node.getChildAt(i);
            labels.add(pkg.toString());
            for (var j = 0; j < pkg.getChildCount(); j++) {
                labels.add("  " + pkg.getChildAt(j));
            }
        }
        return labels;
    }

    /**
     * Opens a type listed under a library, as a double-click does, for tests.
     */
    void openLibraryType(int library, String packageName, String type) {
        var node = (DefaultMutableTreeNode) librariesNode.getChildAt(library);
        load(node);
        for (var i = 0; i < node.getChildCount(); i++) {
            var pkg = (DefaultMutableTreeNode) node.getChildAt(i);
            if (pkg.toString().equals(packageName)) {
                for (var j = 0; j < pkg.getChildCount(); j++) {
                    var child = (DefaultMutableTreeNode) pkg.getChildAt(j);
                    if (child.toString().equals(type)) {
                        var path = new TreePath(child.getPath());
                        setSelectionPath(path);
                        getActionMap().get("openFile").actionPerformed(null);
                    }
                }
            }
        }
    }

    /**
     * How a library is listed: the JDK by its version; a library the build gave after the build tool's name, one the
     * user added to the project (when {@code tool} is null) after "Project", or "JAR" for a jar file.
     */
    private static String libraryLabel(String tool, LibraryIndex index, Library library) {
        if (library.equals(index.jdk())) {
            return index.label(library);
        }
        String source;
        if (library.isFile()) {
            source = "JAR";
        } else {
            source = (tool == null) ? "Project" : tool;
        }
        var text = source + ": " + library.coordinates();
        if (library.scope() != Library.Scope.COMPILE) {
            text += " (" + library.scope().label() + ")";
        }
        return library.hasSources() ? text : text + " — no sources";
    }

    private void rebuildRoot() {
        root.removeAllChildren();
        root.add(projectNode);
        if (librariesNode != null) {
            root.add(librariesNode);
        }
        model.setRoot(root);
        setRootVisible(false);
    }

    /**
     * Reads the folder again after files were added or deleted, keeping the folders that were open open.
     */
    void refresh() {
        if ((projectNode == null) || !(projectNode.getUserObject() instanceof FileNode rootFile)) {
            return;
        }
        var expanded = new HashSet<Path>();
        var open = getExpandedDescendants(new TreePath(projectNode.getPath()));
        while ((open != null) && open.hasMoreElements()) {
            var node = (DefaultMutableTreeNode) open.nextElement().getLastPathComponent();
            if (node.getUserObject() instanceof FileNode file) {
                expanded.add(file.path());
            }
        }
        Path selectedPath = null;
        var selection = getSelectionPath();
        if ((selection != null) && (selection.getLastPathComponent() instanceof DefaultMutableTreeNode node)) {
            if (node.getUserObject() instanceof FileNode file) {
                selectedPath = file.path();
            }
        }
        restoring = true;
        try {
            setRoot(rootFile.path());
            reopen(projectNode, expanded, selectedPath);
        } finally {
            restoring = false;
        }
    }

    /**
     * The names the tree lists in a project folder, opening the folders on the way, for tests.
     */
    List<String> listed(Path folder) {
        var node = projectNode;
        while ((node != null) && (node.getUserObject() instanceof FileNode file) && !file.path().equals(folder)) {
            DefaultMutableTreeNode next = null;
            for (var i = 0; i < node.getChildCount(); i++) {
                var child = (DefaultMutableTreeNode) node.getChildAt(i);
                if ((child.getUserObject() instanceof FileNode inside) && inside.directory() && folder.startsWith(inside.path())) {
                    expandPath(new TreePath(child.getPath()));
                    next = child;
                }
            }
            node = next;
        }
        var names = new ArrayList<String>();
        for (var i = 0; (node != null) && (i < node.getChildCount()); i++) {
            names.add(node.getChildAt(i).toString());
        }
        return names;
    }

    /**
     * Opens a project folder as a click on its handle does, opening the folders it is in first, for tests.
     */
    void expand(Path folder) {
        var parent = folder.getParent();
        if (parent != null) {
            listed(parent);
        }
        var node = folderNode(folder);
        if (node != null) {
            expandPath(new TreePath(node.getPath()));
        }
    }

    /**
     * Closes a project folder that is listed, for tests.
     */
    void collapse(Path folder) {
        var node = folderNode(folder);
        if (node != null) {
            collapsePath(new TreePath(node.getPath()));
        }
    }

    /**
     * Whether a project folder is listed and open, for tests; it opens nothing to find it.
     */
    boolean isExpanded(Path folder) {
        var node = folderNode(folder);
        return (node != null) && isExpanded(new TreePath(node.getPath()));
    }

    /**
     * The node of a project folder among those listed so far, or null.
     */
    private DefaultMutableTreeNode folderNode(Path folder) {
        var node = projectNode;
        while ((node != null) && (node.getUserObject() instanceof FileNode file) && !file.path().equals(folder)) {
            DefaultMutableTreeNode next = null;
            for (var i = 0; i < node.getChildCount(); i++) {
                var child = (DefaultMutableTreeNode) node.getChildAt(i);
                if ((child.getUserObject() instanceof FileNode inside) && folder.startsWith(inside.path())) {
                    next = child;
                }
            }
            node = next;
        }
        return node;
    }

    /**
     * Opens the folder inside a folder just opened when it is the only thing there, and so on down, so a chain of
     * folders that each hold only the next opens at once. It does not while the folders that were open are opened again
     * (one the user closed stays closed), nor into a symbolic link, which could lead back up the tree.
     */
    private void openOnlyFolder(DefaultMutableTreeNode node) {
        if (restoring || (node.getChildCount() != 1)) {
            return;
        }
        var child = (DefaultMutableTreeNode) node.getFirstChild();
        if ((child.getUserObject() instanceof FileNode file) && file.directory() && !Files.isSymbolicLink(file.path())) {
            expandPath(new TreePath(child.getPath()));
        }
    }

    private void reopen(DefaultMutableTreeNode node, Set<Path> expanded, Path selected) {
        for (var i = 0; i < node.getChildCount(); i++) {
            var child = (DefaultMutableTreeNode) node.getChildAt(i);
            if (!(child.getUserObject() instanceof FileNode file)) {
                continue;
            }
            if (file.path().equals(selected)) {
                setSelectionPath(new TreePath(child.getPath()));
            }
            if (file.directory() && expanded.contains(file.path())) {
                expandPath(new TreePath(child.getPath()));
                reopen(child, expanded, selected);
            }
        }
    }

    private void open(TreePath treePath, Consumer<Path> opener, Consumer<LibraryIndex.Type> libraryOpener) {
        if (treePath == null) {
            return;
        }
        var node = (DefaultMutableTreeNode) treePath.getLastPathComponent();
        switch (node.getUserObject()) {
            case FileNode(var path, var directory) when !directory -> opener.accept(path);
            case TypeNode(var type) -> libraryOpener.accept(type);
            default -> {
                // Folders, libraries and packages open by expanding.
            }
        }
    }

    private DefaultMutableTreeNode node(Path path) {
        var directory = Files.isDirectory(path);
        var node = new DefaultMutableTreeNode(new FileNode(path, directory), directory);
        if (directory) {
            node.add(new DefaultMutableTreeNode(PLACEHOLDER, false));
        }
        return node;
    }

    private void load(DefaultMutableTreeNode node) {
        var unloaded = (node.getChildCount() == 1) &&
            PLACEHOLDER.equals(((DefaultMutableTreeNode) node.getFirstChild()).getUserObject());
        if (!unloaded) {
            return;
        }
        if (node.getUserObject() instanceof LibraryNode(var _, var library)) {
            loadLibrary(node, library);
            return;
        }
        if (!(node.getUserObject() instanceof FileNode file) || !file.directory()) {
            return;
        }
        node.removeAllChildren();
        try (var children = Files.list(file.path())) {
            for (var child : children.filter(child -> !ProjectFiles.isIgnored(child)).sorted(FOLDERS_FIRST).toList()) {
                node.add(node(child));
            }
        } catch (IOException _) {
            // An unreadable folder shows as empty.
        }
        model.nodeStructureChanged(node);
    }

    /**
     * Lists a library's types by package, as its sources jar (or, without one, its jar) has them.
     */
    private void loadLibrary(DefaultMutableTreeNode node, Library library) {
        node.removeAllChildren();
        var byPackage = MultimapBuilder.treeKeys().arrayListValues().<String, LibraryIndex.Type>build();
        for (var type : libraries.types(library)) {
            byPackage.put(type.packageName(), type);
        }
        for (var packageName : byPackage.keySet()) {
            var pkg = new DefaultMutableTreeNode(new PackageNode(packageName), true);
            for (var type : byPackage.get(packageName)) {
                pkg.add(new DefaultMutableTreeNode(new TypeNode(type), false));
            }
            node.add(pkg);
        }
        model.nodeStructureChanged(node);
    }

    /**
     * Draws each row with its icon (a folder, a file by its kind, a library, a package, a class), and a file's or
     * folder's name in the colour of its git status, unless it is selected, when the selection's colours keep it readable.
     *
     * <p>Identity class: a Swing component, set up again for each row it paints.
     */
    private final class StatusRenderer extends DefaultTreeCellRenderer {

        @Override
        public Component getTreeCellRendererComponent(JTree tree,
                                                      Object value,
                                                      boolean selected,
                                                      boolean expanded,
                                                      boolean leaf,
                                                      int row,
                                                      boolean focused) {
            super.getTreeCellRendererComponent(tree, value, selected, expanded, leaf, row, focused);
            if (value instanceof DefaultMutableTreeNode shown) {
                var icon = switch (shown.getUserObject()) {
                    case FileNode file when file.directory() -> Icons.FOLDER;
                    case FileNode file -> Icons.forFile(file.path());
                    case LibrariesNode _ -> Icons.LIBRARIES;
                    case LibraryNode _ -> Icons.LIBRARY;
                    case PackageNode _ -> Icons.PACKAGE;
                    case TypeNode _ -> Icons.CLASS;
                    case null, default -> null;
                };
                if (icon != null) {
                    setIcon(icon);
                }
            }
            if (!selected && (value instanceof DefaultMutableTreeNode node) && (node.getUserObject() instanceof FileNode file)) {
                var color = statuses.color(file.path());
                if (color != null) {
                    setForeground(color);
                }
            }
            return this;
        }
    }
}
