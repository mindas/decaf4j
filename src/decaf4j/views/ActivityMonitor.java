package decaf4j.views;

import decaf4j.models.Work;
import decaf4j.process.CpuUse;
import decaf4j.process.CpuUse.Reading;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/**
 * Where decaf4j's CPU goes now, for the status bar and the Activity Monitor: {@link CpuUse} read every
 * {@link #PERIOD_MS} milliseconds on a thread of its own while a window listens, and each kind of work's CPU since the
 * reading before turned into a share of one processor, 100% being one processor busy all the time, as top counts.
 *
 * <p>Besides decaf4j's kinds of {@link Work}, it counts the threads that draw the window ({@link #USER_INTERFACE}),
 * the other threads ({@link #OTHER_THREADS}, virtual threads' carriers among them), the programs started for no kind of
 * work ({@link #OTHER_PROGRAMS}), and what the JVM does for itself ({@link #JVM}): what the process used beyond its
 * threads, which is garbage collection and compiling, and the threads that ended without being counted.
 */
final class ActivityMonitor {

    static final long PERIOD_MS = 2000;

    static final String USER_INTERFACE = "userInterface";
    static final String OTHER_THREADS = "otherThreads";
    static final String OTHER_PROGRAMS = "otherPrograms";
    static final String JVM = "jvm";

    private static final List<Consumer<Snapshot>> LISTENERS = new CopyOnWriteArrayList<>();

    private static ScheduledExecutorService sampler;
    private static Reading previous;
    private static volatile Snapshot latest = Snapshot.EMPTY;

    private ActivityMonitor() {
    }

    /**
     * What a kind of work used, done for a project (empty for decaf4j as a whole), with a detail such as a terminal's
     * name: {@code percent} of one processor since the reading before, and {@code total} nanoseconds since decaf4j
     * started (as far as the threads and programs that did it still say, for those of the JVM's own).
     */
    value record Row(String work, String project, String detail, double percent, long total) {

        /**
         * The work as the Activity Monitor names it, with its detail.
         */
        String label() {
            var name = switch (work) {
                case USER_INTERFACE -> "User interface";
                case OTHER_THREADS -> "Other threads";
                case OTHER_PROGRAMS -> "Other programs";
                case JVM -> "JVM: garbage collection and compiling";
                default -> {
                    var kind = Work.byKey(work);
                    yield (kind == null) ? work : kind.label();
                }
            };
            return detail.isEmpty() ? name : name + " — " + detail;
        }
    }

    /**
     * What the monitor said at a reading: each kind of work's {@link Row}, busiest first; what decaf4j used in all, as a
     * share of one processor, and of that what the programs it started used; and how many processors the computer has.
     */
    value record Snapshot(List<Row> rows, double percent, double programs, int processors) {

        static final Snapshot EMPTY = new Snapshot(List.of(), 0, 0, Runtime.getRuntime().availableProcessors());

        Snapshot {
            rows = List.copyOf(rows);
        }
    }

    /**
     * A row's identity: its work, project and detail.
     */
    private value record Key(String work, String project, String detail) {
    }

    /**
     * Has {@code listener} told, on the event dispatch thread, what each reading says, starting to read when it is the
     * first.
     */
    static synchronized void listen(Consumer<Snapshot> listener) {
        LISTENERS.add(listener);
        if (sampler == null) {
            sampler = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("activity-monitor").factory());
            sampler.scheduleWithFixedDelay(ActivityMonitor::sample, 0, PERIOD_MS, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Stops telling {@code listener}, and stops reading when it was the last.
     */
    static synchronized void unlisten(Consumer<Snapshot> listener) {
        LISTENERS.remove(listener);
        if (LISTENERS.isEmpty() && (sampler != null)) {
            sampler.shutdownNow();
            sampler = null;
            previous = null;
        }
    }

    /**
     * What the last reading said.
     */
    static Snapshot latest() {
        return latest;
    }

    private static void sample() {
        var now = CpuUse.read();
        var snapshot = compare(previous, now, Runtime.getRuntime().availableProcessors());
        previous = now;
        latest = snapshot;
        SwingUtilities.invokeLater(() -> {
            for (var listener : LISTENERS) {
                listener.accept(snapshot);
            }
        });
    }

    /**
     * What a reading says beside the one before it (null for the first, when every share is 0).
     */
    static Snapshot compare(Reading before, Reading now, int processors) {
        var totals = totals(now);
        var earlier = (before == null) ? Map.<Key, Long>of() : totals(before);
        var elapsed = (before == null) ? 0 : now.nanoTime() - before.nanoTime();
        var rows = new ArrayList<Row>();
        for (var entry : totals.entrySet()) {
            var key = entry.getKey();
            var used = entry.getValue() - earlier.getOrDefault(key, 0L);
            rows.add(new Row(key.work(), key.project(), key.detail(), share(used, elapsed), entry.getValue()));
        }
        rows.sort(Comparator.comparingDouble(Row::percent).reversed().thenComparing(Comparator.comparingLong(Row::total).reversed()));
        var programs = sum(now.programs()) - ((before == null) ? 0 : sum(before.programs()));
        var process = now.process() - ((before == null) ? 0 : before.process());
        return new Snapshot(rows, share(process, elapsed) + share(programs, elapsed), share(programs, elapsed), processors);
    }

    /**
     * The CPU used so far by each row's work.
     */
    private static Map<Key, Long> totals(Reading reading) {
        var totals = new HashMap<Key, Long>();
        for (var entry : reading.threads().entrySet()) {
            totals.merge(key(entry.getKey(), false), entry.getValue(), Long::sum);
        }
        for (var entry : reading.programs().entrySet()) {
            totals.merge(key(entry.getKey(), true), entry.getValue(), Long::sum);
        }
        for (var entry : reading.others().entrySet()) {
            totals.merge(new Key(threadWork(entry.getKey()), "", ""), entry.getValue(), Long::sum);
        }
        var threads = sum(reading.threads()) + sum(reading.others());
        totals.put(new Key(JVM, "", ""), Math.max(0, reading.process() - threads));
        return totals;
    }

    private static Key key(CpuUse.Use use, boolean program) {
        var work = (use.work().isEmpty()) ? (program ? OTHER_PROGRAMS : OTHER_THREADS) : use.work();
        var project = (use.owner() == null) ? "" : use.owner().name();
        return new Key(work, project, use.detail());
    }

    /**
     * The work of a thread decaf4j does not count, by its name: drawing the window, a terminal's reading and writing, or
     * other.
     */
    static String threadWork(String name) {
        if (name.startsWith("AWT-") ||
            name.startsWith("Java2D") ||
            name.startsWith("TimerQueue") ||
            name.startsWith("Swing-") ||
            name.equals("InvokeLaterDispatcher")) {
            return USER_INTERFACE;
        }
        if (name.startsWith("terminal ")) {
            return Work.TERMINALS.key();
        }
        return OTHER_THREADS;
    }

    private static long sum(Map<?, Long> values) {
        var total = 0L;
        for (var value : values.values()) {
            total += value;
        }
        return total;
    }

    private static double share(long used, long elapsed) {
        if (elapsed <= 0) {
            return 0;
        }
        return Math.max(0, used * 100.0 / elapsed);
    }
}
