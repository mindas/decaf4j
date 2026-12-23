package decaf4j.views;

import decaf4j.controllers.ProfilerController;
import decaf4j.profile.JavaProcess;
import decaf4j.profile.StackLine;
import decaf4j.profile.ThreadDump;
import decaf4j.profile.ThreadSnapshot;
import decaf4j.profile.ThreadSnapshot.Key;
import decaf4j.profile.ThreadState;
import decaf4j.profile.ThreadTimeline;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import javax.swing.table.TableCellRenderer;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;

/**
 * What a program's threads do: a line of colour for each over time, with its CPU and its stack at any moment, threads
 * with the same stack, and who waits for whom. The program is a JVM that runs, looked at every second, or the dumps in
 * a text file.
 */
final class ThreadsFrame extends JFrame {

    /**
     * How wide a sample is drawn, until there are too many to fit.
     */
    private static final int SAMPLE_WIDTH = 6;

    /**
     * Over how many samples a thread's CPU is taken.
     */
    private static final int CPU_SAMPLES = 3;

    private static final int TIMELINE_COLUMN = 3;

    private final JavaProcess process;
    private final ProfilerController profiler;
    private final ThreadTimeline timeline = new ThreadTimeline();
    private final RowTable<Key> table;
    private final RowTable<ThreadDump.Group> groups = new RowTable<>(List.of(
        new RowTable.Column<>("Threads", group -> group.threads().size(), 60),
        new RowTable.Column<>("State", group -> group.threads().getFirst().state().label(), 100),
        new RowTable.Column<>("In", group -> group.stack().getFirst(), 0),
        new RowTable.Column<>("Names", ThreadsFrame::names, 0)
    ));
    private final DefaultTreeModel locks = new DefaultTreeModel(new DefaultMutableTreeNode());
    private final JTree lockTree = new JTree(locks);
    private final StackView stack;
    private final JTabbedPane tabs = new JTabbedPane();
    private final JLabel status = new JLabel(" ");
    private final JButton deadlock = new JButton();
    private final JCheckBox jvmThreads = new JCheckBox("JVM's own threads");
    private final JButton pause = new JButton("Pause", Icons.PAUSE);
    private final JButton latest = new JButton("Latest");

    /**
     * The number of the sample the user chose to look at, counted from the first ever taken; -1 to follow the latest.
     */
    private int chosen = -1;
    private boolean paused;
    private boolean refreshing;
    private ProfilerController.Watch watch;

    /**
     * Watches a program that runs. {@code dumpHeap} is run by the button for a snapshot of its memory.
     */
    static ThreadsFrame watching(JavaProcess process, ProfilerController profiler, Consumer<StackLine> open, Runnable dumpHeap) {
        var frame = new ThreadsFrame(process.shortName() + " (" + process.pid() + ")", process, profiler, open, dumpHeap);
        frame.watch = profiler.watch(process, new ProfilerController.Watcher() {
            @Override
            public void sampled(ThreadDump dump, long nanoTime) {
                SwingUtilities.invokeLater(() -> frame.add(dump, nanoTime));
            }

            @Override
            public void ended(String problem) {
                SwingUtilities.invokeLater(() -> frame.ended(problem));
            }
        });
        return frame;
    }

    /**
     * Shows the dumps of a text file, as if they were taken a second apart.
     */
    static ThreadsFrame of(Path file, List<ThreadDump> dumps, Consumer<StackLine> open) {
        var frame = new ThreadsFrame(file.getFileName().toString(), null, null, open, null);
        for (var i = 0; i < dumps.size(); i++) {
            frame.timeline.add(dumps.get(i), i * 1_000_000_000L);
        }
        frame.refresh();
        return frame;
    }

    private ThreadsFrame(String name,
                         JavaProcess process,
                         ProfilerController profiler,
                         Consumer<StackLine> open,
                         Runnable dumpHeap) {
        super("Threads of " + name + " — decaf4j", Windows.configuration());
        this.process = process;
        this.profiler = profiler;
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setIconImages(Logo.icons());
        stack = new StackView(open);
        table = new RowTable<>(List.of(
            new RowTable.Column<>("Thread", Key::name, 260),
            new RowTable.Column<>("State", this::stateText, 110),
            new RowTable.Column<>("CPU", this::cpuText, 60),
            new RowTable.Column<>("Over time", _ -> "", 0)
        ));
        table.alignRight(2);
        table.sortBy(0, Comparator.comparing(Key::name, String.CASE_INSENSITIVE_ORDER).reversed());
        table.sortBy(1, Comparator.comparing(this::stateText));
        table.sortBy(2, Comparator.comparingDouble(this::cpu));
        table.getColumnModel().getColumn(TIMELINE_COLUMN).setCellRenderer(new TimelineCell());
        table.getSelectionModel().addListSelectionListener(_ -> ifChosen(this::showThread));
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                chooseSampleAt(event);
            }
        });
        groups.getSelectionModel().addListSelectionListener(_ -> ifChosen(this::showGroup));
        lockTree.setRootVisible(false);
        lockTree.setShowsRootHandles(true);
        lockTree.setCellRenderer(new PlainRenderer());
        lockTree.addTreeSelectionListener(_ -> ifChosen(this::showLocked));
        tabs.addTab("Timeline", new JScrollPane(table));
        tabs.addTab("Same Stacks", new JScrollPane(groups));
        tabs.addTab("Locks", new JScrollPane(lockTree));
        tabs.addChangeListener(_ -> refresh());
        add(toolbar(dumpHeap), BorderLayout.NORTH);
        var split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tabs, stack);
        split.setResizeWeight(0.6);
        split.setDividerLocation(430);
        add(split, BorderLayout.CENTER);
        add(legend(), BorderLayout.SOUTH);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                if (watch != null) {
                    watch.close();
                }
            }
        });
        setSize(1200, 780);
        Windows.centreOnOpener(this);
    }

    private JComponent toolbar(Runnable dumpHeap) {
        var bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        if (process != null) {
            pause.addActionListener(_ -> togglePause());
            bar.add(pause);
            bar.add(DiffFrame.button("Find Lock Holders", """
                Look at the threads once more with the java.util.concurrent locks they hold. The program stands still \
                while the JVM looks through its heap.""", this::takeWithLocks));
            bar.add(DiffFrame.button("Memory Snapshot…", "Write the program's heap to a file, and show what is in it", dumpHeap));
        }
        latest.setToolTipText("Follow the program again, rather than the moment chosen by a click on the timeline");
        latest.addActionListener(_ -> choose(-1));
        latest.setEnabled(false);
        bar.add(latest);
        jvmThreads.setToolTipText("Show the JVM's own threads too, such as its compilers, which run no Java code");
        jvmThreads.addActionListener(_ -> refresh());
        bar.add(jvmThreads);
        for (var each : List.of(pause, latest, jvmThreads)) {
            each.setFocusable(false);
        }
        deadlock.setFocusable(false);
        deadlock.setVisible(false);
        deadlock.addActionListener(_ -> tabs.setSelectedIndex(2));
        Theme.follow(deadlock, () -> deadlock.setForeground(Theme.color(ColorScheme.Key.CONSOLE_ERROR)));
        bar.add(deadlock);
        bar.add(Box.createHorizontalStrut(6));
        bar.add(status);
        return bar;
    }

    private static JComponent legend() {
        var bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 4));
        for (var state : ThreadState.values()) {
            var swatch = new JComponent() {
                @Override
                protected void paintComponent(Graphics graphics) {
                    graphics.setColor(color(state));
                    graphics.fillRect(0, 0, getWidth(), getHeight());
                }
            };
            swatch.setPreferredSize(new Dimension(14, 10));
            var item = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
            item.add(swatch);
            item.add(new JLabel(state.label()));
            bar.add(item);
        }
        return bar;
    }

    static Color color(ThreadState state) {
        return Theme.color(switch (state) {
            case RUNNING -> ColorScheme.Key.TERMINAL_GREEN;
            case IO -> ColorScheme.Key.TERMINAL_BLUE;
            case BLOCKED -> ColorScheme.Key.TERMINAL_RED;
            case WAITING -> ColorScheme.Key.TERMINAL_BRIGHT_BLACK;
            case TIMED_WAITING -> ColorScheme.Key.TERMINAL_YELLOW;
        });
    }

    private void togglePause() {
        paused = !paused;
        watch.pause(paused);
        pause.setText(paused ? "Resume" : "Pause");
        pause.setIcon(paused ? Icons.RESUME : Icons.PAUSE);
    }

    /**
     * Takes one dump with every lock's holder, and shows it: the samples taken every second leave the holders of
     * {@code java.util.concurrent} locks out, as finding them stops the program for long.
     */
    private void takeWithLocks() {
        profiler.threads(process, new ProfilerController.Answer<>() {
            @Override
            public void done(ThreadDump dump) {
                SwingUtilities.invokeLater(() -> {
                    add(dump, System.nanoTime());
                    choose(timeline.dropped() + timeline.size() - 1);
                    tabs.setSelectedIndex(2);
                });
            }

            @Override
            public void failed(String problem) {
                SwingUtilities.invokeLater(() -> ended(problem));
            }
        });
    }

    private void ended(String problem) {
        if (watch != null) {
            watch.close();
        }
        pause.setEnabled(false);
        status.setText("No longer watching: " + problem);
        status.setToolTipText(problem);
    }

    /**
     * Adds what the program's threads did at {@code nanoTime}.
     */
    void add(ThreadDump dump, long nanoTime) {
        timeline.add(dump, nanoTime);
        refresh();
    }

    ThreadTimeline timeline() {
        return timeline;
    }

    RowTable<Key> table() {
        return table;
    }

    RowTable<ThreadDump.Group> groups() {
        return groups;
    }

    JTree lockTree() {
        return lockTree;
    }

    JTabbedPane tabs() {
        return tabs;
    }

    StackView stack() {
        return stack;
    }

    /**
     * What the button that tells of a deadlock says; null while there is none.
     */
    String deadlockText() {
        return deadlock.isVisible() ? deadlock.getText() : null;
    }

    /**
     * The place in the timeline of the sample shown: the one chosen, while it is kept, else the latest.
     */
    private int shown() {
        var place = chosen - timeline.dropped();
        return ((chosen < 0) || (place < 0)) ? timeline.size() - 1 : place;
    }

    /**
     * Shows the sample with that number, counted from the first ever taken; -1 to follow the latest.
     */
    void choose(int sample) {
        chosen = sample;
        latest.setEnabled(sample >= 0);
        refresh();
    }

    private void chooseSampleAt(MouseEvent event) {
        var column = table.columnAtPoint(event.getPoint());
        if ((column != TIMELINE_COLUMN) || timeline.isEmpty() || !SwingUtilities.isLeftMouseButton(event)) {
            return;
        }
        var cell = table.getCellRect(0, column, false);
        var sample = sampleAt(event.getX() - cell.x, cell.width);
        if (sample < timeline.size()) {
            choose(timeline.dropped() + sample);
        }
    }

    private boolean fits(int width) {
        return timeline.size() * SAMPLE_WIDTH <= width;
    }

    private int sampleAt(int x, int width) {
        return fits(width) ? x / SAMPLE_WIDTH : (int) ((long) Math.clamp(x, 0, width - 1) * timeline.size() / width);
    }

    /**
     * Runs {@code show} when the user chose another row, not when rows are filled in again, which clears the choice for
     * a moment: the stack would lose its own chosen line and place each second.
     */
    private void ifChosen(Runnable show) {
        if (!refreshing) {
            show.run();
        }
    }

    private void refresh() {
        if (timeline.isEmpty()) {
            return;
        }
        refreshing = true;
        try {
            fill();
        } finally {
            refreshing = false;
        }
    }

    private void fill() {
        var dump = timeline.dump(shown());
        var keys = timeline.threads(jvmThreads.isSelected());
        table.setRows(keys);
        showStatus(dump);
        var rings = dump.deadlocks();
        deadlock.setVisible(!rings.isEmpty());
        deadlock.setText((rings.size() == 1) ? "Deadlock: " + rings.getFirst().size() + " threads" : rings.size() + " deadlocks");
        switch (tabs.getSelectedIndex()) {
            case 1 -> {
                var before = groups.selected();
                groups.setRows(dump.groups());
                for (var i = 0; (i < groups.rows().size()) && (before != null); i++) {
                    if (groups.rows().get(i).stack().equals(before.stack())) {
                        groups.setRowSelectionInterval(i, i);
                    }
                }
                showGroup();
            }
            case 2 -> showLocks(dump, rings);
            default -> showThread();
        }
    }

    private void showStatus(ThreadDump dump) {
        if (!pause.isEnabled()) {
            return;
        }
        var javaThreads = dump.threads().stream().filter(thread -> !thread.isJvmOwn()).count();
        var when = (process == null) ? dump.time() : String.format(Locale.ROOT, "at %.0f s", timeline.seconds(shown()));
        status.setText(javaThreads + " threads" + (when.isEmpty() ? "" : ", " + when));
    }

    private void showThread() {
        var key = table.selected();
        if ((key == null) || timeline.isEmpty()) {
            stack.show("Choose a thread to see its stack; click on its line to see an earlier moment", List.of());
            return;
        }
        show(timeline.dump(shown()), timeline.dump(shown()).thread(key), key);
    }

    private void show(ThreadDump dump, ThreadSnapshot thread, Key key) {
        if (thread == null) {
            stack.show(key.name() + " isn't there at this moment", List.of());
            return;
        }
        stack.show(about(dump, thread), thread.stack());
    }

    /**
     * What a thread does, and for whom it waits, in a line.
     */
    private static String about(ThreadDump dump, ThreadSnapshot thread) {
        var text = thread.name() + (thread.daemon() ? " (daemon)" : "") + ": " + stateInText(thread.state());
        if (thread.waitingFor() != null) {
            var holder = dump.holder(thread.waitingFor());
            text += (thread.entering() ? ", to lock " : ", on ") + thread.waitingFor();
            text += (holder == null) ? "" : ", held by " + holder.name();
        }
        var heldUp = dump.heldUpBy(thread);
        return heldUp.isEmpty() ? text : text + "; holds up " + GitActions.count(heldUp.size(), "thread");
    }

    private static String stateInText(ThreadState state) {
        return (state == ThreadState.IO) ? "in I/O" : state.label().toLowerCase(Locale.ROOT);
    }

    private void showGroup() {
        var group = groups.selected();
        if (group == null) {
            stack.show("Choose a row to see the stack its threads share", List.of());
        } else {
            stack.show(GitActions.count(group.threads().size(), "thread") + ": " + names(group), group.stack());
        }
    }

    private static String names(ThreadDump.Group group) {
        return group.threads().stream().map(ThreadSnapshot::name).collect(Collectors.joining(", "));
    }

    /**
     * A thread in the tree of locks, with the dump it is from.
     */
    private value record Locked(ThreadDump dump, ThreadSnapshot thread) {

        @Override
        public String toString() {
            return about(dump, thread);
        }
    }

    private void showLocks(ThreadDump dump, List<List<ThreadSnapshot>> rings) {
        var root = new DefaultMutableTreeNode();
        for (var ring : rings) {
            var node = new DefaultMutableTreeNode("Deadlock: each of these waits for a lock the next one holds, the last for the first's");
            ring.forEach(thread -> node.add(new DefaultMutableTreeNode(new Locked(dump, thread))));
            root.add(node);
        }
        for (var thread : dump.jamming()) {
            root.add(heldUp(dump, thread, new HashSet<>()));
        }
        if (root.isLeaf()) {
            root.add(new DefaultMutableTreeNode("No thread waits for a lock another is known to hold"));
        }
        var before = selectedKey();
        locks.setRoot(root);
        for (var row = 0; row < lockTree.getRowCount(); row++) {
            lockTree.expandRow(row);
        }
        for (var row = 0; (row < lockTree.getRowCount()) && (before != null); row++) {
            if ((lockedAt(row) instanceof Locked(_, var thread)) && thread.key().equals(before)) {
                lockTree.setSelectionRow(row);
                break;
            }
        }
        showLocked();
    }

    private static DefaultMutableTreeNode heldUp(ThreadDump dump, ThreadSnapshot thread, Set<Key> above) {
        var node = new DefaultMutableTreeNode(new Locked(dump, thread));
        if (above.add(thread.key())) {
            dump.heldUpBy(thread).forEach(each -> node.add(heldUp(dump, each, above)));
        }
        return node;
    }

    private Object lockedAt(int row) {
        return ((DefaultMutableTreeNode) lockTree.getPathForRow(row).getLastPathComponent()).getUserObject();
    }

    private Object chosenLock() {
        var path = lockTree.getSelectionPath();
        return (path == null) ? null : ((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject();
    }

    private Key selectedKey() {
        return (chosenLock() instanceof Locked(_, var thread)) ? thread.key() : null;
    }

    private void showLocked() {
        if (chosenLock() instanceof Locked(var dump, var thread)) {
            show(dump, thread, thread.key());
        } else {
            stack.show("A thread is shown with those it holds up under it; choose one to see its stack", List.of());
        }
    }

    private String stateText(Key key) {
        var state = timeline.isEmpty() ? null : timeline.state(key, shown());
        return (state == null) ? "" : state.label();
    }

    private double cpu(Key key) {
        return timeline.isEmpty() ? -1 : timeline.cpu(key, shown() - CPU_SAMPLES, shown());
    }

    private String cpuText(Key key) {
        var cpu = cpu(key);
        return (cpu < 0) ? "" : String.format(Locale.ROOT, "%.0f %%", cpu);
    }

    /**
     * A tree's rows as plain text, without the icons of files and folders.
     */
    static final class PlainRenderer extends DefaultTreeCellRenderer {

        PlainRenderer() {
            setLeafIcon(null);
            setOpenIcon(null);
            setClosedIcon(null);
        }
    }

    /**
     * Draws a thread's states over time in the row's last column, and a line at the sample shown when one was chosen.
     * When there are more samples than room, each point shows the state of its samples that matters most.
     */
    private final class TimelineCell extends JComponent implements TableCellRenderer {

        private Key key;

        @Override
        public Component getTableCellRendererComponent(JTable owner, Object value, boolean selected, boolean focused, int row, int column) {
            key = table.rows().get(row);
            return this;
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            var top = 4;
            var height = getHeight() - (2 * top);
            var step = fits(getWidth()) ? SAMPLE_WIDTH : 1;
            for (var x = 0; x < Math.min(getWidth(), timeline.size() * SAMPLE_WIDTH); x += step) {
                var state = (step == 1) ? worst(x) : timeline.state(key, x / SAMPLE_WIDTH);
                if (state != null) {
                    graphics.setColor(color(state));
                    graphics.fillRect(x, top, step, height);
                }
            }
            if (chosen >= 0) {
                var at = fits(getWidth())
                    ? (shown() * SAMPLE_WIDTH) + (SAMPLE_WIDTH / 2)
                    : (int) ((long) shown() * getWidth() / timeline.size());
                graphics.setColor(UIManager.getColor("Label.foreground"));
                graphics.fillRect(at, 0, 2, getHeight());
            }
        }

        private ThreadState worst(int x) {
            ThreadState worst = null;
            for (var i = sampleAt(x, getWidth()); i <= sampleAt(x + 1, getWidth()); i++) {
                var state = timeline.state(key, i);
                if ((state != null) && ((worst == null) || (weight(state) > weight(worst)))) {
                    worst = state;
                }
            }
            return worst;
        }

        private static int weight(ThreadState state) {
            return switch (state) {
                case BLOCKED -> 4;
                case RUNNING -> 3;
                case IO -> 2;
                case TIMED_WAITING -> 1;
                case WAITING -> 0;
            };
        }
    }
}
