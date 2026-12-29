package decaf4j.views;

import decaf4j.controllers.ProfilerController;
import decaf4j.flight.CallTree;
import decaf4j.flight.Finding;
import decaf4j.flight.FlightRecording;
import decaf4j.flight.Hotspots;
import decaf4j.flight.Hotspots.Spot;
import decaf4j.flight.RemoteRecording;
import decaf4j.flight.Span;
import decaf4j.flight.WaitKind;
import decaf4j.flight.Weighted;
import decaf4j.models.Work;
import decaf4j.process.CpuUse;
import decaf4j.profile.StackLine;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.LongFunction;
import java.util.function.Predicate;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * What a Flight Recorder recording tells: the program's CPU, memory and pauses over time, what may be slowing it, and where
 * it runs, waits and allocates, for all the time or a part of it. The recording is a file, or one still going on on a
 * server, looked at again as the user asks.
 */
final class FlightFrame extends JFrame {

    /**
     * When a new recording is first looked at, so that there is something to see.
     */
    private static final int FIRST_LOOK_MILLIS = 10_000;

    private static final int LOOK_MILLIS = 60_000;

    /**
     * What a flame graph can be drawn of.
     */
    private enum Subject {
        CPU("CPU"),
        WAITING("Waiting"),
        ALLOCATIONS("Allocations");

        private final String label;

        Subject(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * What is shown, worked out from a recording and the choices made.
     */
    private value record Shown(List<Finding> findings,
                               CallTree tree,
                               LongFunction<String> amount,
                               List<Spot> cpu,
                               List<Spot> waits,
                               List<Spot> allocations,
                               Predicate<String> ours) {
    }

    private value record Choices(Span part, Subject subject, boolean ownOnly, boolean idle) {
    }

    private final ProfilerController profiler;
    private final HeapFrame.Host host;

    /**
     * The recording that goes on, or null for a file's.
     */
    private final RemoteRecording remote;
    private final Path file;
    private final Map<String, Boolean> own = new ConcurrentHashMap<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
        CpuUse.threads("recording-questions", new CpuUse.Use(Work.PROFILING.key(), null))
    );
    private final FlightTimeline timeline = new FlightTimeline(_ -> refresh());
    private final RowTable<Finding> findings = new RowTable<>(List.of(
        new RowTable.Column<>("About", finding -> finding.kind().label(), 90),
        new RowTable.Column<>("What", Finding::what, 0),
        new RowTable.Column<>("How much", Finding::detail, 0)
    ));
    private final FlameGraph flames;
    private final JComboBox<Subject> subject = new JComboBox<>(Subject.values());
    private final RowTable<Spot> cpu = new RowTable<>(List.of(
        new RowTable.Column<>("CPU", spot -> share(spot.weight(), cpuTotal()), 70),
        new RowTable.Column<>("With calls", spot -> share(spot.total(), cpuTotal()), 80),
        new RowTable.Column<>("Place", spot -> place(spot.place()), 0)
    ));
    private final RowTable<Spot> waits = new RowTable<>(List.of(
        new RowTable.Column<>("Waited", spot -> seconds(spot.weight()), 80),
        new RowTable.Column<>("Times", Spot::count, 70),
        new RowTable.Column<>("Longest", spot -> seconds(spot.longest()), 80),
        new RowTable.Column<>("For", Spot::what, 0),
        new RowTable.Column<>("Place", spot -> place(spot.place()), 0)
    ));
    private final RowTable<Spot> allocations = new RowTable<>(List.of(
        new RowTable.Column<>("Allocated", spot -> share(spot.weight(), allocatedTotal()), 80),
        new RowTable.Column<>("Class", Spot::what, 0),
        new RowTable.Column<>("Place", spot -> place(spot.place()), 0)
    ));
    private final JLabel noAllocations = new JLabel();
    private final JTabbedPane tabs = new JTabbedPane();
    private final StackView stack;
    private final JLabel status = new JLabel(" ");
    private final JCheckBox ownOnly = new JCheckBox("Count in my code");
    private final JCheckBox idle = new JCheckBox("Sleeping and idle threads");
    private final JButton whole = new JButton("Whole Time");
    private final JButton look = new JButton("Look Again", Icons.REFRESH);
    private final JCheckBox often = new JCheckBox("Every minute");
    private final JButton stop = new JButton("Stop", Icons.STOP);
    private final JButton save = new JButton("Save As…", Icons.SAVE);
    private final Timer first = new Timer(FIRST_LOOK_MILLIS, _ -> look());
    private final Timer regular = new Timer(LOOK_MILLIS, _ -> look());

    private FlightRecording recording;

    /**
     * The part of the recording that is shown.
     */
    private FlightRecording part;
    private boolean looking;
    private boolean stopping;

    /**
     * Counts what was asked of {@link #worker}, so that only the last answer is shown.
     */
    private int asked;

    static FlightFrame of(Path file, ProfilerController profiler, HeapFrame.Host host) {
        var frame = new FlightFrame(file.getFileName().toString(), file, null, profiler, host);
        frame.status.setText("Reading…");
        profiler.readRecording(file, frame.answer());
        return frame;
    }

    /**
     * Shows a recording that goes on, a moment after it began and then as the user asks. Closing the window ends it.
     */
    static FlightFrame recording(RemoteRecording remote, ProfilerController profiler, HeapFrame.Host host) {
        Path file;
        try {
            file = Files.createTempFile("decaf4j-recording", ".jfr");
        } catch (IOException e) {
            throw new IllegalStateException("There is no folder for temporary files", e);
        }
        var name = remote.jvm().shortName() + " on " + remote.server().name();
        var frame = new FlightFrame(name, file, remote, profiler, host);
        frame.status.setText("Recording. The first look is in a few seconds.");
        frame.first.setRepeats(false);
        frame.first.start();
        return frame;
    }

    private FlightFrame(String name, Path file, RemoteRecording remote, ProfilerController profiler, HeapFrame.Host host) {
        super("Recording: " + name + " — decaf4j", Windows.configuration());
        this.file = file;
        this.remote = remote;
        this.profiler = profiler;
        this.host = host;
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setIconImages(Logo.icons());
        stack = new StackView(host::openLine);
        flames = new FlameGraph(host::openLine);
        ownOnly.setSelected(true);
        listen(findings, Finding::what, Finding::place, Finding::stack);
        for (var table : List.of(cpu, waits, allocations)) {
            listen(table, spot -> place(spot.place()), Spot::place, Spot::stack);
        }
        List.of(0, 1).forEach(cpu::alignRight);
        List.of(0, 1, 2).forEach(waits::alignRight);
        allocations.alignRight(0);
        cpu.sortBy(0, Comparator.comparingLong(Spot::weight));
        cpu.sortBy(1, Comparator.comparingLong(Spot::total));
        waits.sortBy(0, Comparator.comparingLong(Spot::weight));
        waits.sortBy(1, Comparator.comparingInt(Spot::count));
        waits.sortBy(2, Comparator.comparingLong(Spot::longest));
        allocations.sortBy(0, Comparator.comparingLong(Spot::weight));
        tabs.addTab("Findings", new JScrollPane(findings));
        tabs.addTab("Flame Graph", flamePage());
        tabs.addTab("CPU", new JScrollPane(cpu));
        tabs.addTab("Waiting", new JScrollPane(waits));
        tabs.addTab("Allocations", allocationsPage());
        tabs.addChangeListener(_ -> showStack());
        var top = new JPanel(new BorderLayout());
        top.add(toolbar(), BorderLayout.NORTH);
        top.add(timeline, BorderLayout.CENTER);
        add(top, BorderLayout.NORTH);
        var split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tabs, stack);
        split.setResizeWeight(0.7);
        split.setDividerLocation(330);
        add(split, BorderLayout.CENTER);
        showStack();
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                closed();
            }
        });
        setSize(1200, 820);
        Windows.centreOnOpener(this);
    }

    private interface Part<T, R> {

        R of(T row);
    }

    private <T> void listen(RowTable<T> table, Part<T, String> name, Part<T, StackLine> place, Part<T, List<StackLine>> lines) {
        table.getSelectionModel().addListSelectionListener(_ -> {
            var row = table.selected();
            if (row != null) {
                stack.show(name.of(row), lines.of(row));
            }
        });
        table.onActivate(row -> {
            if (place.of(row) != null) {
                host.openLine(place.of(row));
            }
        });
    }

    private JComponent toolbar() {
        var bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        if (remote != null) {
            look.setToolTipText("Bring what was recorded so far from the server. The JVM writes it to a file for that.");
            look.addActionListener(_ -> look());
            often.setToolTipText("Look again each minute");
            often.addActionListener(_ -> {
                if (often.isSelected()) {
                    regular.restart();
                } else {
                    regular.stop();
                }
            });
            stop.setToolTipText("Bring the last of it, end the recording, and remove its files from the server");
            stop.addActionListener(_ -> stop());
            List.of(look, often, stop).forEach(bar::add);
        }
        save.addActionListener(_ -> save());
        bar.add(save);
        whole.setToolTipText("Show all of the time again, not the part chosen on the timeline");
        whole.addActionListener(_ -> timeline.choose(null));
        whole.setEnabled(false);
        bar.add(whole);
        ownOnly.setToolTipText("Count what the JDK and libraries do for the line of the project's code that called them");
        ownOnly.addActionListener(_ -> refresh());
        bar.add(ownOnly);
        for (var each : List.of(look, often, stop, save, whole, ownOnly, idle)) {
            each.setFocusable(false);
        }
        idle.setToolTipText("Count threads that sleep, and pools' threads that wait for work, which hold nothing up");
        idle.addActionListener(_ -> refresh());
        bar.add(idle);
        bar.add(status);
        return bar;
    }

    private JComponent flamePage() {
        var search = new JTextField(20);
        search.putClientProperty("JTextField.placeholderText", "Highlight a class or method");
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                flames.search(search.getText());
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                flames.search(search.getText());
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                flames.search(search.getText());
            }
        });
        subject.addActionListener(_ -> refresh());
        var bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        bar.add(subject);
        bar.add(search);
        var hint = new JLabel("Click a bar to look closer, one above it to look at more; double-click to open its source");
        hint.setForeground(Theme.hint());
        bar.add(hint);
        var page = new JPanel(new BorderLayout());
        page.add(bar, BorderLayout.NORTH);
        page.add(new JScrollPane(flames), BorderLayout.CENTER);
        return page;
    }

    private JComponent allocationsPage() {
        noAllocations.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        noAllocations.setVisible(false);
        noAllocations.setText("Allocations were not recorded. On Java 15 and older they are only when asked for, as they cost more there.");
        var page = new JPanel(new BorderLayout());
        page.add(noAllocations, BorderLayout.NORTH);
        page.add(new JScrollPane(allocations), BorderLayout.CENTER);
        return page;
    }

    private ProfilerController.Answer<FlightRecording> answer() {
        return new ProfilerController.Answer<>() {
            @Override
            public void done(FlightRecording result) {
                SwingUtilities.invokeLater(() -> {
                    looking = false;
                    show(result);
                });
            }

            @Override
            public void failed(String problem) {
                SwingUtilities.invokeLater(() -> {
                    looking = false;
                    status.setText(problem);
                    status.setToolTipText(problem);
                    enableButtons();
                    if (stopping) {
                        end();
                    }
                });
            }
        };
    }

    private void show(FlightRecording result) {
        if (!isDisplayable() && (remote != null)) {
            return;
        }
        recording = result;
        timeline.show(result);
        status.setText(about());
        status.setToolTipText(((remote != null) && remote.hasOthers())
            ? "Something else records this JVM too, so the file may have more in it than decaf4j asked for, such as environment variables"
            : null);
        enableButtons();
        refresh();
        if (stopping) {
            end();
        } else if ((remote != null) && remote.isEnded()) {
            // Its time was over: what it left on the server is cleared away.
            end();
        }
    }

    private String about() {
        var text = seconds(recording.span().millis()) + " recorded";
        if (remote == null) {
            return text;
        }
        text += ", looked at " + LocalTime.now().truncatedTo(ChronoUnit.SECONDS);
        return remote.hasOthers() ? text + ". Others record this JVM too" : text;
    }

    void look() {
        if (looking || stopping || remote.isEnded()) {
            return;
        }
        first.stop();
        bring("Looking…");
    }

    private void bring(String doing) {
        looking = true;
        status.setText(doing);
        enableButtons();
        profiler.fetch(remote, file, answer());
    }

    /**
     * Brings what was recorded a last time, then ends the recording.
     */
    void stop() {
        if (stopping || remote.isEnded()) {
            return;
        }
        stopping = true;
        first.stop();
        regular.stop();
        if (looking) {
            enableButtons();
        } else {
            bring("Stopping…");
        }
    }

    private void end() {
        first.stop();
        regular.stop();
        often.setSelected(false);
        profiler.stop(remote, new ProfilerController.Answer<>() {
            @Override
            public void done(RemoteRecording ended) {
                SwingUtilities.invokeLater(() -> {
                    var had = (recording == null) ? "Nothing was recorded" : about();
                    status.setText(had + ". Stopped, and its files on the server removed.");
                    enableButtons();
                });
            }

            @Override
            public void failed(String problem) {
                SwingUtilities.invokeLater(() -> {
                    status.setText("Not stopped: " + problem + ". It stops by itself when its time is over.");
                    enableButtons();
                });
            }
        });
    }

    private void closed() {
        first.stop();
        regular.stop();
        worker.shutdownNow();
        if (remote == null) {
            return;
        }
        if (!remote.isEnded()) {
            end();
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException _) {
            // It is in the folder of temporary files.
        }
    }

    private void enableButtons() {
        var going = (remote != null) && !remote.isEnded() && !stopping;
        look.setEnabled(going && !looking);
        often.setEnabled(going);
        stop.setEnabled(going);
        save.setEnabled(recording != null);
    }

    private void save() {
        var chooser = new JFileChooser();
        chooser.setDialogTitle("Save the Recording As");
        var name = (remote == null) ? file.getFileName().toString() : remote.jvm().shortName() + ".jfr";
        chooser.setSelectedFile(new File(name));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        var target = chooser.getSelectedFile().toPath();
        if (Files.exists(target) && !confirmed(target)) {
            return;
        }
        try {
            Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Cannot save it: " + e.getMessage(), "Profile", JOptionPane.WARNING_MESSAGE);
        }
    }

    private boolean confirmed(Path target) {
        var question = target.getFileName() + " exists. Replace it?";
        return JOptionPane.showConfirmDialog(this, question, "Save", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION;
    }

    /**
     * Works out what to show anew, for the part of the time and the choices made.
     */
    private void refresh() {
        whole.setEnabled(timeline.part() != null);
        if (recording == null) {
            return;
        }
        asked++;
        var number = asked;
        var from = recording;
        var choices = new Choices(timeline.part(), (Subject) subject.getSelectedItem(), ownOnly.isSelected(), idle.isSelected());
        if (worker.isShutdown()) {
            return;
        }
        worker.execute(() -> {
            var chosen = (choices.part() == null) ? from : from.within(choices.part());
            var shown = workOut(chosen, choices, isOwn(from));
            SwingUtilities.invokeLater(() -> {
                if (number == asked) {
                    part = chosen;
                    fill(shown);
                }
            });
        });
    }

    /**
     * What tells the user's own classes: those of the project, or, for a program that is of another, all but the JDK's.
     */
    private Predicate<String> isOwn(FlightRecording from) {
        Predicate<String> ofProject = name -> own.computeIfAbsent(name, host::isOwn);
        var known = from.samples().stream()
            .flatMap(sample -> sample.stack().stream())
            .anyMatch(line -> ofProject.test(line.className()));
        return known ? ofProject : name -> !Hotspots.isJdk(name);
    }

    private static Shown workOut(FlightRecording chosen, Choices choices, Predicate<String> ours) {
        var counted = choices.ownOnly() ? ours : null;
        var held = chosen.waits().stream()
            .filter(wait -> choices.idle() || (!wait.idle() && (wait.kind() != WaitKind.SLEEP)))
            .toList();
        List<? extends Weighted> drawn = switch (choices.subject()) {
            case CPU -> chosen.samples();
            case WAITING -> held;
            case ALLOCATIONS -> chosen.allocations();
        };
        LongFunction<String> amount = switch (choices.subject()) {
            case CPU -> count -> count + ((count == 1) ? " sample" : " samples");
            case WAITING -> FlightFrame::seconds;
            case ALLOCATIONS -> Sizes::bytes;
        };
        return new Shown(
            Finding.of(chosen, ours),
            CallTree.of(drawn),
            amount,
            Hotspots.of(chosen.samples(), _ -> "", counted),
            Hotspots.of(held, FlightFrame::what, counted),
            Hotspots.of(chosen.allocations(), FlightRecording.Allocation::type, counted),
            ours
        );
    }

    private static String what(FlightRecording.Wait wait) {
        return wait.on().isEmpty() ? wait.kind().label() : wait.kind().label() + ": " + wait.on();
    }

    private void fill(Shown shown) {
        findings.setRows(shown.findings());
        flames.show(shown.tree(), shown.ours(), shown.amount());
        cpu.setRows(shown.cpu());
        waits.setRows(shown.waits());
        allocations.setRows(shown.allocations());
        noAllocations.setVisible(recording.allocations().isEmpty());
        showStack();
    }

    /**
     * Shows the stack of the row chosen in the tab on view.
     */
    private void showStack() {
        switch (tabs.getSelectedIndex()) {
            case 0 -> showStack(findings.selected() == null ? null : findings.selected().what(),
                findings.selected() == null ? List.of() : findings.selected().stack());
            case 2 -> showStack(cpu.selected());
            case 3 -> showStack(waits.selected());
            case 4 -> showStack(allocations.selected());
            default -> stack.show("", List.of());
        }
    }

    private void showStack(Spot spot) {
        showStack((spot == null) ? null : place(spot.place()), (spot == null) ? List.of() : spot.stack());
    }

    private void showStack(String about, List<StackLine> lines) {
        stack.show((about == null) ? "Choose a row to see how it was called; double-click it to open its source" : about, lines);
    }

    private long cpuTotal() {
        return (part == null) ? 0 : part.samples().size();
    }

    private long allocatedTotal() {
        return (part == null) ? 0 : part.allocations().stream().mapToLong(FlightRecording.Allocation::bytes).sum();
    }

    private static String place(StackLine line) {
        return (line == null) ? "(not known)" : line.toString();
    }

    private static String share(long weight, long total) {
        return String.format(Locale.ROOT, "%.1f %%", 100.0 * weight / Math.max(1, total));
    }

    private static String seconds(long millis) {
        return (millis < 1000) ? millis + " ms" : String.format(Locale.ROOT, "%,.1f s", millis / 1000.0);
    }

    FlightTimeline timeline() {
        return timeline;
    }

    RowTable<Finding> findings() {
        return findings;
    }

    RowTable<Spot> cpu() {
        return cpu;
    }

    RowTable<Spot> waits() {
        return waits;
    }

    RowTable<Spot> allocations() {
        return allocations;
    }

    FlameGraph flames() {
        return flames;
    }

    JTabbedPane tabs() {
        return tabs;
    }

    StackView stack() {
        return stack;
    }

    String status() {
        return status.getText();
    }

    FlightRecording recording() {
        return recording;
    }

    RemoteRecording remote() {
        return remote;
    }
}
