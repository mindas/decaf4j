package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.navigation.ClassSearch;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * Navigate › Go to Class and Go to File: a field to type part of a name in, and the classes or files that match, listed
 * as it is typed with the letters that matched in bold and where each is in grey. Up and Down choose one, Enter or a
 * click opens it, Escape closes. The project's classes are searched, and with "Include libraries", or the Go to Class
 * key pressed again, those of its libraries and the JDK too; likewise the project's files, and with "Include ignored
 * folders", or the Go to File key again, those of its build output and dependencies too. Search Everywhere, which
 * Shift pressed twice opens, finds classes and files at once, with an icon telling which is which, and widens to all
 * of those with "Include non-project items" or Shift pressed twice again. Where files are searched, "Exclude
 * worktrees", on at first, leaves out the git worktrees inside the project, such as .claude/worktrees: each is a copy
 * of the project, whose files would bury its own. Files are listed in the background, as a project's folders can hold
 * many.
 */
final class GoToPopup extends JDialog {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    private static final int LIMIT = 200;

    /**
     * What the popup finds, and its words for it.
     */
    enum Kind {

        CLASS(
            "Go to Class",
            "Classes",
            "Include libraries",
            IdeAction.GO_TO_CLASS,
            "Libraries and the JDK too: the Go to Class key",
            "Type part of a class's name: SetDia or SD finds SettingsDialog, views.Set looks in views",
            "class",
            "classes",
            "in the project, its libraries and the JDK"
        ),
        FILE(
            "Go to File",
            "Files",
            "Include ignored folders",
            IdeAction.GO_TO_FILE,
            "Build output and dependencies too (target, build, node_modules and the like): the Go to File key",
            "Type part of a file's name: IdeFr or IF.java finds IdeFrame.java, views/Ide looks in views, :120 opens at line 120",
            "file",
            "files",
            "in the project and its ignored folders"
        ),
        EVERYWHERE(
            "Search Everywhere",
            "Classes and Files",
            "Include non-project items",
            IdeAction.SEARCH_EVERYWHERE,
            "Libraries, the JDK and ignored folders too: press Shift twice",
            "Type part of a class's or a file's name: SetDia finds SettingsDialog, IF.java finds IdeFrame.java",
            "class or file",
            "classes and files",
            "in the project, its libraries, the JDK and its ignored folders"
        );

        private final String title;
        private final String heading;
        private final String wider;
        private final IdeAction action;
        private final String widerTip;
        private final String hint;
        private final String one;
        private final String many;
        private final String widerWhere;

        Kind(String title,
             String heading,
             String wider,
             IdeAction action,
             String widerTip,
             String hint,
             String one,
             String many,
             String widerWhere) {
            this.title = title;
            this.heading = heading;
            this.wider = wider;
            this.action = action;
            this.widerTip = widerTip;
            this.hint = hint;
            this.one = one;
            this.many = many;
            this.widerWhere = widerWhere;
        }
    }

    /**
     * Where the classes or files come from, and what opening one does. For files, {@code entries} is called on a
     * background thread, and should stop early when {@code cancelled} says so; {@code withWorktrees} says whether the
     * files of the git worktrees inside the project are wanted.
     */
    interface Source {

        List<ClassSearch.Entry> entries(boolean wider, boolean withWorktrees, BooleanSupplier cancelled) throws Exception;

        /**
         * Opens what was chosen; {@code query} is what was typed, which for a file may end with a line to open it at.
         */
        void open(ClassSearch.Entry entry, String query);
    }

    private final Kind kind;
    private final Source source;
    private final JTextField field = new JTextField();
    private final DefaultListModel<ClassSearch.Match> model = new DefaultListModel<>();
    private final JList<ClassSearch.Match> list = new JList<>(model);
    private final JCheckBox libraries;

    /**
     * "Exclude worktrees", where files are searched; null in Go to Class.
     */
    private final JCheckBox noWorktrees;
    private final JLabel status = new JLabel(" ");

    /**
     * Shift pressed twice in Search Everywhere, which widens it; null in the other popups.
     */
    private final DoubleShift doubleShift;

    /**
     * Counts the lists asked for, so a list that comes after a newer one was asked for (or after the popup closed) is
     * dropped.
     */
    private final AtomicInteger generation = new AtomicInteger();

    /**
     * What is searched; null while files are being listed.
     */
    private List<ClassSearch.Entry> entries;
    private String problem;

    GoToPopup(Window owner, Kind kind, Source source, String text) {
        super(owner, kind.title, ModalityType.MODELESS);
        this.kind = kind;
        this.source = source;
        libraries = new JCheckBox(kind.wider);
        noWorktrees = (kind == Kind.CLASS) ? null : new JCheckBox("Exclude worktrees", true);
        setUndecorated(true);
        layOut();
        field.setText(text);
        field.selectAll();
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                search();
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                search();
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                search();
            }
        });
        libraries.addActionListener(_ -> {
            load();
            field.requestFocusInWindow();
        });
        if (noWorktrees != null) {
            noWorktrees.addActionListener(_ -> {
                load();
                field.requestFocusInWindow();
            });
        }
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new MatchRenderer(kind == Kind.EVERYWHERE));
        list.setFocusable(false);
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                var index = list.locationToIndex(event.getPoint());
                if ((index >= 0) && list.getCellBounds(index, index).contains(event.getPoint())) {
                    list.setSelectedIndex(index);
                    openSelected();
                }
            }
        });
        bindKeys();
        doubleShift = (kind == Kind.EVERYWHERE) ? DoubleShift.install(this, this::toggleLibraries) : null;
        addWindowFocusListener(new WindowAdapter() {
            @Override
            public void windowLostFocus(WindowEvent event) {
                // Clicking elsewhere closes it, as a popup.
                dispose();
            }
        });
        load();
        var width = 680;
        var height = 440;
        setSize(width, height);
        if (owner != null) {
            setLocation(owner.getX() + ((owner.getWidth() - width) / 2), owner.getY() + (owner.getHeight() / 8));
        }
    }

    void ask() {
        setVisible(true);
        field.requestFocusInWindow();
    }

    @Override
    public void dispose() {
        generation.incrementAndGet();
        if (doubleShift != null) {
            doubleShift.remove();
        }
        super.dispose();
    }

    /**
     * Gets what is searched, with or without the wider set as the box says: classes at once, files on a virtual
     * thread, searching them when they come.
     */
    private void load() {
        var wider = libraries.isSelected();
        var asked = generation.incrementAndGet();
        if (kind == Kind.CLASS) {
            use(list(wider, () -> false));
            return;
        }
        entries = null;
        problem = null;
        search();
        Thread.ofVirtual().name("go-to-file").start(() -> {
            var listing = list(wider, () -> generation.get() != asked);
            SwingUtilities.invokeLater(() -> {
                if (generation.get() == asked) {
                    use(listing);
                }
            });
        });
    }

    /**
     * What a source gave: the classes or files, or why there are none.
     */
    private value record Listing(List<ClassSearch.Entry> entries, String problem) {
    }

    private Listing list(boolean wider, BooleanSupplier cancelled) {
        try {
            var withWorktrees = (noWorktrees != null) && !noWorktrees.isSelected();
            return new Listing(source.entries(wider, withWorktrees, cancelled), null);
        } catch (Exception e) {
            return new Listing(List.of(), "Cannot list the " + kind.many + ": " + e.getMessage());
        }
    }

    private void use(Listing listing) {
        entries = listing.entries();
        problem = listing.problem();
        search();
    }

    /**
     * Whether the files are still being listed.
     */
    boolean loading() {
        return entries == null;
    }

    private void layOut() {
        var top = new JPanel(new BorderLayout(8, 4));
        var title = new JLabel(kind.heading);
        title.putClientProperty(FlatClientProperties.STYLE_CLASS, "h4");
        top.add(title, BorderLayout.WEST);
        libraries.setFocusable(false);
        Keymap.tooltip(libraries, kind.action, kind.widerTip, " again");
        var boxes = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
        if (noWorktrees != null) {
            noWorktrees.setFocusable(false);
            noWorktrees.setToolTipText("Leave out the git worktrees inside the project, such as .claude/worktrees");
            boxes.add(noWorktrees);
        }
        boxes.add(libraries);
        top.add(boxes, BorderLayout.EAST);
        top.add(field, BorderLayout.SOUTH);
        var scroll = new JScrollPane(list);
        scroll.setPreferredSize(new Dimension(0, 300));
        Theme.follow(status, () -> status.setForeground(Theme.hint()));
        var content = new JPanel(new BorderLayout(0, 6));
        content.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Theme.hint()),
            BorderFactory.createEmptyBorder(8, 10, 6, 10)
        ));
        content.add(top, BorderLayout.NORTH);
        content.add(scroll, BorderLayout.CENTER);
        content.add(status, BorderLayout.SOUTH);
        setContentPane(content);
    }

    private void bindKeys() {
        var keys = field.getInputMap(JComponent.WHEN_FOCUSED);
        var actions = field.getActionMap();
        keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "next");
        keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), "previous");
        keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_DOWN, 0), "pageDown");
        keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_UP, 0), "pageUp");
        keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "open");
        keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "close");
        actions.put("next", action(() -> move(1)));
        actions.put("previous", action(() -> move(-1)));
        actions.put("pageDown", action(() -> move(Math.max(1, list.getVisibleRowCount()))));
        actions.put("pageUp", action(() -> move(-Math.max(1, list.getVisibleRowCount()))));
        actions.put("open", action(this::openSelected));
        actions.put("close", action(this::dispose));
        // The popup's own key, pressed again here, takes in the libraries (or the ignored folders) or leaves them out.
        var root = getRootPane();
        for (var key : Keymap.current().keys(kind.action)) {
            root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(key, "libraries");
        }
        root.getActionMap().put("libraries", action(this::toggleLibraries));
    }

    private static AbstractAction action(Runnable run) {
        return new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                run.run();
            }
        };
    }

    private void move(int by) {
        if (model.isEmpty()) {
            return;
        }
        var index = Math.clamp(list.getSelectedIndex() + by, 0, model.getSize() - 1);
        list.setSelectedIndex(index);
        list.ensureIndexIsVisible(index);
    }

    /**
     * Lists the classes or files that match the field's text, closest first, with the closest chosen.
     */
    private void search() {
        model.clear();
        if (entries == null) {
            status.setText("Listing the project's files…");
            return;
        }
        var result = switch (kind) {
            case CLASS -> ClassSearch.search(field.getText(), entries, LIMIT);
            case FILE -> ClassSearch.searchFiles(field.getText(), entries, LIMIT);
            case EVERYWHERE -> ClassSearch.searchEverywhere(field.getText(), entries, LIMIT);
        };
        model.addAll(result.matches());
        if (!model.isEmpty()) {
            list.setSelectedIndex(0);
            list.ensureIndexIsVisible(0);
        }
        var where = libraries.isSelected() ? kind.widerWhere : "in the project";
        if (problem != null) {
            status.setText(problem);
        } else if (field.getText().isBlank()) {
            status.setText(kind.hint);
        } else if (result.total() == 0) {
            status.setText("No " + kind.one + " matches " + where);
        } else if (result.total() > result.matches().size()) {
            status.setText("The first " + result.matches().size() + " of " + result.total() + " " + kind.many + " that match " + where);
        } else if (result.total() == 1) {
            status.setText("1 " + kind.one + " matches " + where);
        } else {
            status.setText(result.total() + " " + kind.many + " match " + where);
        }
    }

    /**
     * Opens the chosen class or file and closes the popup.
     */
    void openSelected() {
        var match = list.getSelectedValue();
        if (match == null) {
            return;
        }
        var query = field.getText();
        dispose();
        source.open(match.entry(), query);
    }

    void toggleLibraries() {
        libraries.doClick();
    }

    JTextField field() {
        return field;
    }

    JCheckBox librariesBox() {
        return libraries;
    }

    /**
     * "Exclude worktrees", or null in Go to Class, for tests.
     */
    JCheckBox worktreesBox() {
        return noWorktrees;
    }

    String status() {
        return status.getText();
    }

    /**
     * The classes or files listed, each as its name and where it is, for tests.
     */
    List<String> labels() {
        var labels = new ArrayList<String>();
        for (var i = 0; i < model.getSize(); i++) {
            var entry = model.getElementAt(i).entry();
            labels.add(entry.detail().isEmpty() ? name(entry) : name(entry) + " " + entry.detail());
        }
        return labels;
    }

    void select(int index) {
        list.setSelectedIndex(index);
    }

    int selectedIndex() {
        return list.getSelectedIndex();
    }

    private static String name(ClassSearch.Entry entry) {
        var function = (entry instanceof ClassSearch.ProjectClass project) && project.isFunction();
        return function ? entry.name() + "()" : entry.name();
    }

    /**
     * A match as its name, with the letters typed in bold, and where the class is, in grey.
     */
    private static final class MatchRenderer extends DefaultListCellRenderer {

        /**
         * Whether each match shows an icon telling a class from a file, where both are listed.
         */
        private final boolean icons;

        MatchRenderer(boolean icons) {
            this.icons = icons;
        }

        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
            super.getListCellRendererComponent(list, "", index, selected, focused);
            if (value instanceof ClassSearch.Match match) {
                if (icons) {
                    setIcon((match.entry() instanceof ClassSearch.ProjectFile(var file, _, _)) ? Icons.forFile(file) : Icons.CLASS);
                }
                var name = match.entry().name();
                var bold = new HashSet<>(match.positions());
                var html = new StringBuilder("<html><nobr>");
                for (var i = 0; i < name.length(); i++) {
                    var c = HTML.escape(name.substring(i, i + 1));
                    html.append(bold.contains(i) ? "<b><u>" + c + "</u></b>" : c);
                }
                if ((match.entry() instanceof ClassSearch.ProjectClass project) && project.isFunction()) {
                    html.append("()");
                }
                var grey = selected ? getForeground() : Theme.hint();
                html.append("&nbsp;&nbsp;&nbsp;<font color='").append(hex(grey)).append("'>");
                html.append(HTML.escape(match.entry().detail())).append("</font></nobr></html>");
                setText(html.toString());
            }
            return this;
        }

        private static String hex(Color color) {
            return "#%02x%02x%02x".formatted(color.getRed(), color.getGreen(), color.getBlue());
        }
    }
}
