package decaf4j.views;

import decaf4j.controllers.ProfilerController;
import decaf4j.models.Work;
import decaf4j.process.CpuUse;
import decaf4j.profile.HeapComparison;
import decaf4j.profile.HeapSnapshot;
import decaf4j.profile.HeapSnapshot.ClassTotal;
import decaf4j.profile.HeapSnapshot.DuplicateString;
import decaf4j.profile.HeapSnapshot.Suspect;
import decaf4j.profile.HeapThread;
import decaf4j.profile.StackLine;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * What is in a heap dump: what may be leaking, its classes, the objects that keep the most in memory, its threads and
 * the strings it has several of; and for an object chosen in any of these, its fields, what refers to it, and why it is
 * in memory. Another dump of the same program can be compared with it.
 */
final class HeapFrame extends JFrame {

    /**
     * What the window asks of the IDE: to show where something is in the source.
     */
    interface Host {

        void openLine(StackLine line);

        void openClass(String className);

        /**
         * Whether a class is of the project's own code.
         */
        default boolean isOwn(String className) {
            return false;
        }
    }

    /**
     * The most of a class's instances listed.
     */
    private static final int INSTANCES = 1000;

    private static final int STRINGS = 500;

    private final Path file;
    private final ProfilerController profiler;
    private final Host host;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final JLabel step = new JLabel("Reading…");
    private final JProgressBar progress = new JProgressBar(0, 1000);
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
        CpuUse.threads("heap-questions", new CpuUse.Use(Work.PROFILING.key(), null))
    );

    /**
     * The dump, once it has been read. What takes long is asked on {@link #worker}, which closes it after the last
     * question; what is quick, such as an object's size, is asked where it is shown.
     */
    private HeapSnapshot snapshot;
    private final JTabbedPane tabs = new JTabbedPane();
    private RowTable<Suspect> suspects;
    private RowTable<ClassTotal> classes;
    private RowTable<Integer> instances;
    private HeapTree biggest;
    private RowTable<HeapThread> threads;
    private RowTable<DuplicateString> strings;
    private HeapTree fields;
    private HeapTree referrers;
    private HeapTree paths;
    private final JTabbedPane explorer = new JTabbedPane();
    private final JLabel explored = new JLabel("Choose an object above to see what is in it and what keeps it in memory");
    private int object = -1;
    private String filter = "";
    private boolean stringsAsked;

    HeapFrame(Path file, ProfilerController profiler, Host host) {
        super("Memory: " + file.getFileName() + " — decaf4j", Windows.configuration());
        this.file = file;
        this.profiler = profiler;
        this.host = host;
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setIconImages(Logo.icons());
        var waiting = new JPanel();
        waiting.setLayout(new BoxLayout(waiting, BoxLayout.Y_AXIS));
        step.setAlignmentX(CENTER_ALIGNMENT);
        waiting.add(step);
        waiting.add(Box.createVerticalStrut(8));
        waiting.add(progress);
        var middle = new JPanel(new GridBagLayout());
        middle.add(waiting);
        add(middle, BorderLayout.CENTER);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                end();
            }
        });
        setSize(1200, 820);
        Windows.centreOnOpener(this);
        profiler.openHeap(file, this::showProgress, closed, new ProfilerController.Answer<>() {
            @Override
            public void done(HeapSnapshot result) {
                SwingUtilities.invokeLater(() -> opened(result));
            }

            @Override
            public void failed(String problem) {
                SwingUtilities.invokeLater(() -> {
                    step.setText("Cannot read " + file.getFileName() + ": " + problem);
                    progress.setVisible(false);
                });
            }
        });
    }

    private void showProgress(String what, double fraction) {
        SwingUtilities.invokeLater(() -> {
            step.setText(what + "…");
            progress.setValue((int) (fraction * 1000));
        });
    }

    /**
     * Gives back the dump's memory, once the questions under way are answered.
     */
    private void end() {
        if (closed.compareAndSet(false, true)) {
            if (snapshot != null) {
                worker.execute(snapshot::close);
            }
            worker.shutdown();
        }
    }

    private <T> void ask(Supplier<T> question, Consumer<T> answer) {
        if (closed.get()) {
            return;
        }
        worker.execute(() -> {
            if (closed.get()) {
                return;
            }
            var result = question.get();
            SwingUtilities.invokeLater(() -> {
                if (!closed.get()) {
                    answer.accept(result);
                }
            });
        });
    }

    /**
     * How {@link HeapTree}s ask: a lambda can't stand for a generic method.
     */
    private final class Questions implements HeapTree.Questions {

        @Override
        public <T> void ask(Supplier<T> question, Consumer<T> answer) {
            HeapFrame.this.ask(question, answer);
        }
    }

    private void opened(HeapSnapshot result) {
        snapshot = result;
        if (closed.get()) {
            snapshot.close();
            return;
        }
        getContentPane().removeAll();
        suspects = suspectTable();
        classes = classTable();
        instances = instanceTable();
        threads = threadTable();
        strings = stringTable();
        biggest = tree(HeapTree.Shows.DOMINATED);
        fields = tree(HeapTree.Shows.FIELDS);
        referrers = tree(HeapTree.Shows.REFERRERS);
        paths = tree(HeapTree.Shows.REFERRERS);
        biggest.addTreeSelectionListener(_ -> explore(biggest.object()));
        for (var each : List.of(fields, referrers, paths)) {
            each.onActivate(this::explore);
        }
        tabs.addTab("Suspects", new JScrollPane(suspects));
        tabs.addTab("Classes", classesTab());
        tabs.addTab("Biggest Objects", new JScrollPane(biggest));
        tabs.addTab("Threads", threadsTab());
        tabs.addTab("Duplicate Strings", new JScrollPane(strings));
        tabs.addChangeListener(_ -> askForStrings());
        explorer.addTab("Fields", new JScrollPane(fields));
        explorer.addTab("Referred to By", new JScrollPane(referrers));
        explorer.addTab("Why It Is in Memory", new JScrollPane(paths));
        explorer.addChangeListener(_ -> fillExplorer());
        var below = new JPanel(new BorderLayout());
        explored.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        below.add(explored, BorderLayout.NORTH);
        below.add(explorer, BorderLayout.CENTER);
        var split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tabs, below);
        split.setResizeWeight(0.55);
        split.setDividerLocation(420);
        add(header(), BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
        revalidate();
        repaint();
        showClasses();
        biggest.show(-1);
        ask(snapshot::suspects, found -> {
            suspects.setRows(found);
            if (!found.isEmpty()) {
                suspects.setRowSelectionInterval(0, 0);
            }
        });
        ask(snapshot::threads, threads::setRows);
    }

    private JComponent header() {
        var bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        bar.add(
            DiffFrame.button(
                "Compare with an Earlier One…",
                "See which classes grew since an earlier snapshot of the same program: what grows each time may leak",
                this::chooseEarlier
            )
        );
        var text = Sizes.bytes(snapshot.reachableBytes()) + " in " + Sizes.count(snapshot.reachableCount()) + " objects";
        if (snapshot.weaklyReachableCount() > 0) {
            text += ", " + Sizes.count(snapshot.weaklyReachableCount()) + " of them held only by weak or soft references";
        }
        if (snapshot.unreachableBytes() > 0) {
            text += "; " + Sizes.bytes(snapshot.unreachableBytes()) + " of garbage not shown";
        }
        if (snapshot.isTruncated()) {
            text += "; the file is cut short, so objects are missing";
        }
        bar.add(new JLabel(text));
        return bar;
    }

    private HeapTree tree(HeapTree.Shows shows) {
        var tree = new HeapTree(snapshot, new Questions(), shows);
        tree.onMenu(() -> objectMenu(tree.object()));
        return tree;
    }

    private JPopupMenu objectMenu(int chosen) {
        var menu = new JPopupMenu();
        var explore = new JMenuItem("Explore Object");
        explore.addActionListener(_ -> explore(chosen));
        menu.add(explore);
        var named = snapshot.classNamedBy(chosen);
        menu.add(classItem((named == null) ? snapshot.className(chosen) : named));
        return menu;
    }

    private JMenuItem classItem(String className) {
        var item = new JMenuItem("Go to Class", Icons.CLASS);
        item.addActionListener(_ -> host.openClass(className.replace("[]", "")));
        return item;
    }

    private RowTable<Suspect> suspectTable() {
        var table = new RowTable<Suspect>(List.of(
            new RowTable.Column<>("Keeps memory", this::suspectName, 0),
            new RowTable.Column<>("Objects", suspect -> Sizes.count(suspect.count()), 90),
            new RowTable.Column<>("Retained", suspect -> Sizes.bytes(suspect.retained()), 100),
            new RowTable.Column<>("Of the heap", suspect -> Sizes.percent(suspect.retained(), snapshot.reachableBytes()), 90),
            new RowTable.Column<>("It gathers in", this::gathers, 0)
        ));
        alignRight(table, 1, 2, 3);
        table.getSelectionModel().addListSelectionListener(_ -> {
            var chosen = table.selected();
            if (chosen != null) {
                explore((chosen.accumulator() >= 0) ? chosen.accumulator() : chosen.objects().getFirst());
            }
        });
        table.onMenu(() -> objectMenu(table.selected().objects().getFirst()));
        return table;
    }

    private String suspectName(Suspect suspect) {
        var first = suspect.objects().getFirst();
        return (suspect.count() == 1) ? name(first) : suspect.className();
    }

    private String gathers(Suspect suspect) {
        return (suspect.accumulator() < 0) ? "many objects, none of them large" : name(suspect.accumulator());
    }

    private String name(int each) {
        return (HeapTree.typeText(snapshot, each) + " " + HeapTree.textOf(snapshot, each)).strip();
    }

    private RowTable<ClassTotal> classTable() {
        var table = new RowTable<ClassTotal>(List.of(
            new RowTable.Column<>("Class", ClassTotal::name, 0),
            new RowTable.Column<>("Objects", total -> Sizes.count(total.count()), 100),
            new RowTable.Column<>("Shallow", total -> Sizes.bytes(total.shallow()), 100),
            new RowTable.Column<>("Retained", total -> Sizes.bytes(total.retained()), 100)
        ));
        alignRight(table, 1, 2, 3);
        table.sortBy(0, Comparator.comparing(ClassTotal::name).reversed());
        table.sortBy(1, Comparator.comparingLong(ClassTotal::count));
        table.sortBy(2, Comparator.comparingLong(ClassTotal::shallow));
        table.sortBy(3, Comparator.comparingLong(ClassTotal::retained));
        table.getSelectionModel().addListSelectionListener(event -> {
            var chosen = table.selected();
            if ((chosen != null) && !event.getValueIsAdjusting()) {
                ask(() -> snapshot.instances(chosen.type(), INSTANCES), found -> {
                    if (chosen.equals(table.selected())) {
                        instances.setRows(found);
                    }
                });
            }
        });
        table.onActivate(chosen -> host.openClass(chosen.name().replace("[]", "")));
        table.onMenu(() -> {
            var menu = new JPopupMenu();
            menu.add(classItem(table.selected().name()));
            return menu;
        });
        return table;
    }

    private RowTable<Integer> instanceTable() {
        var table = new RowTable<Integer>(List.of(
            new RowTable.Column<>(
                "Largest objects of the class",
                each -> snapshot.address(each) + " " + HeapTree.textOf(snapshot, each),
                0
            ),
            new RowTable.Column<>("Retained", each -> Sizes.bytes(snapshot.retained(each)), 100)
        ));
        alignRight(table, 1);
        table.getSelectionModel().addListSelectionListener(_ -> {
            if (table.selected() != null) {
                explore(table.selected());
            }
        });
        table.onMenu(() -> objectMenu(table.selected()));
        return table;
    }

    private RowTable<HeapThread> threadTable() {
        return new RowTable<>(List.of(
            new RowTable.Column<>("Thread", thread -> snapshot.describe(thread.object()), 0),
            new RowTable.Column<>("Retained", thread -> Sizes.bytes(snapshot.retained(thread.object())), 100)
        ));
    }

    private RowTable<DuplicateString> stringTable() {
        var table = new RowTable<DuplicateString>(List.of(
            new RowTable.Column<>("Text", string -> string.text().replace('\n', ' '), 0),
            new RowTable.Column<>("Copies", string -> Sizes.count(string.count()), 100),
            new RowTable.Column<>("Wasted", string -> Sizes.bytes(string.wasted()), 100)
        ));
        alignRight(table, 1, 2);
        table.sortBy(1, Comparator.comparingInt(DuplicateString::count));
        table.sortBy(2, Comparator.comparingLong(DuplicateString::wasted));
        return table;
    }

    private static void alignRight(RowTable<?> table, int... columns) {
        for (var column : columns) {
            table.alignRight(column);
        }
    }

    private JComponent classesTab() {
        var field = new JTextField();
        field.putClientProperty("JTextField.placeholderText", "Classes whose name has…");
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                filter(field.getText());
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                filter(field.getText());
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
            }
        });
        var left = new JPanel(new BorderLayout());
        left.add(field, BorderLayout.NORTH);
        left.add(new JScrollPane(classes), BorderLayout.CENTER);
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, new JScrollPane(instances));
        split.setResizeWeight(0.6);
        split.setDividerLocation(700);
        return split;
    }

    private JComponent threadsTab() {
        var stack = new StackView(host::openLine);
        threads.alignRight(1);
        threads.getSelectionModel().addListSelectionListener(_ -> {
            var chosen = threads.selected();
            if (chosen != null) {
                stack.show(name(chosen.object()), chosen.stack());
                explore(chosen.object());
            }
        });
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(threads), stack);
        split.setResizeWeight(0.4);
        split.setDividerLocation(440);
        return split;
    }

    /**
     * Lists only the classes whose name has {@code text} in it, in capitals or not.
     */
    void filter(String text) {
        filter = text.strip().toLowerCase(Locale.ROOT);
        showClasses();
    }

    private void showClasses() {
        classes.setRows(snapshot.classes().stream().filter(each -> each.name().toLowerCase(Locale.ROOT).contains(filter)).toList());
    }

    /**
     * Looks for duplicate strings when their tab is first opened, as reading every string takes a while.
     */
    private void askForStrings() {
        if (!stringsAsked && (tabs.getSelectedIndex() == tabs.indexOfTab("Duplicate Strings"))) {
            stringsAsked = true;
            ask(() -> snapshot.duplicateStrings(STRINGS), strings::setRows);
        }
    }

    /**
     * Shows an object below: its fields, what refers to it, and why it is in memory.
     */
    void explore(int chosen) {
        if ((chosen < 0) || (chosen == object)) {
            return;
        }
        object = chosen;
        explored.setText(
            name(chosen) + " — " + snapshot.address(chosen) + ", takes " + Sizes.bytes(snapshot.shallow(chosen)) + ", keeps "
                + Sizes.bytes(snapshot.retained(chosen)) + " in memory"
        );
        fillExplorer();
    }

    private void fillExplorer() {
        if (object < 0) {
            return;
        }
        switch (explorer.getSelectedIndex()) {
            case 0 -> fields.show(object);
            case 1 -> referrers.show(object);
            default -> paths.showPaths(object);
        }
    }

    private void chooseEarlier() {
        var chooser = new JFileChooser(file.toAbsolutePath().getParent().toFile());
        chooser.setDialogTitle("Compare with an Earlier Snapshot");
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            compare(chooser.getSelectedFile().toPath());
        }
    }

    /**
     * Reads an earlier dump, and adds a tab of the classes that changed since.
     */
    void compare(Path earlier) {
        var name = earlier.getFileName().toString();
        var label = new JLabel("Reading " + name + "…");
        label.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        var panel = new JPanel(new BorderLayout());
        panel.add(label, BorderLayout.NORTH);
        tabs.addTab("Since " + name, panel);
        tabs.setSelectedComponent(panel);
        profiler.openHeap(earlier, (_, _) -> { }, closed, new ProfilerController.Answer<>() {
            @Override
            public void done(HeapSnapshot before) {
                SwingUtilities.invokeLater(() -> {
                    if (closed.get()) {
                        before.close();
                        return;
                    }
                    ask(() -> {
                        try (before) {
                            return HeapComparison.compare(before, snapshot);
                        }
                    }, changes -> {
                        label.setText(changes.size() + " classes changed since " + name);
                        panel.add(new JScrollPane(changeTable(changes)), BorderLayout.CENTER);
                        panel.revalidate();
                    });
                });
            }

            @Override
            public void failed(String problem) {
                SwingUtilities.invokeLater(() -> label.setText("Cannot read " + name + ": " + problem));
            }
        });
    }

    private RowTable<HeapComparison.Change> changeTable(List<HeapComparison.Change> changes) {
        var table = new RowTable<HeapComparison.Change>(List.of(
            new RowTable.Column<>("Class", HeapComparison.Change::name, 0),
            new RowTable.Column<>("Objects", change -> Sizes.count(change.countAfter()), 100),
            new RowTable.Column<>("Change", change -> Sizes.change(change.count(), Sizes.count(change.count())), 100),
            new RowTable.Column<>("Shallow", change -> Sizes.change(change.shallow(), Sizes.bytes(change.shallow())), 110),
            new RowTable.Column<>("Retained", change -> Sizes.change(change.retained(), Sizes.bytes(change.retained())), 110)
        ));
        alignRight(table, 1, 2, 3, 4);
        table.sortBy(0, Comparator.comparing(HeapComparison.Change::name).reversed());
        table.sortBy(1, Comparator.comparingLong(HeapComparison.Change::countAfter));
        table.sortBy(2, Comparator.comparingLong(HeapComparison.Change::count));
        table.sortBy(3, Comparator.comparingLong(HeapComparison.Change::shallow));
        table.sortBy(4, Comparator.comparingLong(HeapComparison.Change::retained));
        table.onActivate(chosen -> host.openClass(chosen.name().replace("[]", "")));
        table.setRows(changes);
        return table;
    }

    boolean isReady() {
        return (snapshot != null) && !suspects.rows().isEmpty() && (biggest.getRowCount() > 1);
    }

    String waitingText() {
        return step.getText();
    }

    JTabbedPane tabs() {
        return tabs;
    }

    JTabbedPane explorer() {
        return explorer;
    }

    RowTable<Suspect> suspects() {
        return suspects;
    }

    RowTable<ClassTotal> classes() {
        return classes;
    }

    RowTable<Integer> instances() {
        return instances;
    }

    HeapTree biggest() {
        return biggest;
    }

    HeapTree fields() {
        return fields;
    }

    HeapTree referrers() {
        return referrers;
    }

    HeapTree paths() {
        return paths;
    }

    RowTable<HeapThread> threads() {
        return threads;
    }

    RowTable<DuplicateString> strings() {
        return strings;
    }

    String explored() {
        return explored.getText();
    }
}
