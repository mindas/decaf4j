package decaf4j.process;

import com.sun.management.OperatingSystemMXBean;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadFactory;

/**
 * Where decaf4j's CPU goes: the CPU time of its threads and of the programs it starts, by the work they do and whom
 * they do it for, for the Activity Monitor.
 *
 * <p>Work is tagged with a {@link Use}: a kind of work, named by the caller ({@code "javaAnalysis"}), the {@link Owner}
 * it is done for (a project's window), and a detail, such as a terminal's name. A thread made by {@link #threads}
 * counts its CPU for its use, and {@link #as} counts what runs inside it for another. The JVM measures the CPU of
 * platform threads only, not of virtual threads, so the work counted runs on platform threads; work that mostly waits
 * for the programs it starts, such as git's, runs on virtual threads that only tag it ({@link #virtualThreads}).
 *
 * <p>A program started while work is tagged counts for that work ({@link #watch(Process, String)}), with the programs
 * it starts in turn. While it runs, its CPU is read from {@code /proc} on Linux, its children's included, those that
 * ended too (as the kernel adds them to their parent's); elsewhere, from what the JDK says of each process still
 * running. When it ends, what the kernel says decaf4j's ended children used gives its total.
 */
public final class CpuUse {

    /**
     * The clock ticks a second that {@code /proc} counts CPU time in on Linux (USER_HZ, the same on every architecture
     * the JDK runs on there).
     */
    private static final long TICKS_PER_SECOND = 100;

    private static final long NANOS_PER_TICK = 1_000_000_000L / TICKS_PER_SECOND;

    private static final Path PROC = Path.of("/proc");

    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();

    private static final ScopedValue<Use> CURRENT = ScopedValue.newInstance();

    /**
     * Each counted thread that is alive, with the use it counts for now and its CPU time when it began to.
     */
    private static final Map<Thread, Counted> COUNTED = new ConcurrentHashMap<>();

    /**
     * The CPU time counted threads gave each use before their last change of use, or before they ended.
     */
    private static final Map<Use, Long> CHARGED = new ConcurrentHashMap<>();

    /**
     * Each program watched that has not ended, by its process id.
     */
    private static final Map<Long, Program> RUNNING = new ConcurrentHashMap<>();

    /**
     * The CPU time of the programs watched that have ended, with their children's, by use.
     */
    private static final Map<Use, Long> ENDED = new ConcurrentHashMap<>();

    /**
     * What decaf4j's children that ended had used when one last ended, in nanoseconds; guarded by the class.
     */
    private static long reaped = endedChildren();

    private CpuUse() {
    }

    /**
     * Whom work is done for: a project's window, by its project's name, which changes when another project opens in it.
     *
     * <p>Identity class: each window has its own, and the counts of two windows of the same name are told apart by it.
     */
    public static final class Owner {

        private volatile String name;

        public Owner(String name) {
            this.name = name;
        }

        public String name() {
            return name;
        }

        public void rename(String newName) {
            name = newName;
        }
    }

    /**
     * A kind of work, by the key its caller names it with, done for {@code owner} (null for decaf4j as a whole), with a
     * detail such as a terminal's name, empty when there is none.
     */
    public value record Use(String work, Owner owner, String detail) {

        public Use {
            detail = (detail == null) ? "" : detail;
        }

        public Use(String work, Owner owner) {
            this(work, owner, "");
        }

        public Use withDetail(String newDetail) {
            return new Use(work, owner, newDetail);
        }
    }

    /**
     * A program watched that still runs: its process id, the name of its command, the use it counts for, and the CPU
     * time it and its children have used, in nanoseconds.
     */
    public value record Running(long pid, String command, Use use, long cpu) {
    }

    /**
     * What decaf4j has used, in nanoseconds of CPU time, when read at {@code nanoTime}: its process as a whole
     * ({@code process}, the JVM's own work such as garbage collection and compiling included), its counted threads by
     * use ({@code threads}, those that ended included), the other threads that are alive by name ({@code others}), and
     * the programs it started by use ({@code programs}, those that ended included), with those that still run.
     */
    public value record Reading(long nanoTime,
                                long process,
                                Map<Use, Long> threads,
                                Map<String, Long> others,
                                Map<Use, Long> programs,
                                List<Running> running) {

        public Reading {
            threads = Map.copyOf(threads);
            others = Map.copyOf(others);
            programs = Map.copyOf(programs);
            running = List.copyOf(running);
        }
    }

    /**
     * A thread's use now, and its CPU time when it took it.
     */
    private value record Mark(Use use, long cpu) {
    }

    /**
     * A counted thread's mark, which only the thread itself changes.
     *
     * <p>Identity class: the shared, changing state of one thread.
     */
    private static final class Counted {

        private volatile Mark mark;

        private Counted(Mark mark) {
            this.mark = mark;
        }
    }

    /**
     * A program watched: its process id, the name of its command, the use it counts for, and the CPU time last read for
     * it and its children.
     *
     * <p>Identity class: the changing state of one process.
     */
    private static final class Program {

        private final long pid;
        private final String command;
        private final Use use;
        private volatile long seen;

        private Program(long pid, String command, Use use) {
            this.pid = pid;
            this.command = command;
            this.use = use;
        }
    }

    /**
     * Makes daemon platform threads named {@code name} that count their CPU for {@code use}, and tag the work they run
     * with it, so the programs it starts count for it too.
     */
    public static ThreadFactory threads(String name, Use use) {
        var builder = Thread.ofPlatform().daemon().name(name);
        return task -> builder.unstarted(() -> runCounted(use, task));
    }

    /**
     * Makes virtual threads named {@code name} that tag the work they run with {@code use}, for work that waits for the
     * programs it starts rather than using CPU itself: the programs count for it, the threads themselves do not.
     */
    public static ThreadFactory virtualThreads(String name, Use use) {
        var builder = Thread.ofVirtual().name(name);
        return task -> builder.unstarted(() -> ScopedValue.where(CURRENT, use).run(task));
    }

    /**
     * Starts {@code work} on a thread of its own named {@code name}, counting for {@code use}.
     */
    public static Thread start(String name, Use use, Runnable work) {
        var thread = threads(name, use).newThread(work);
        thread.start();
        return thread;
    }

    /**
     * Runs {@code work} on this thread counting for {@code use}, with the programs it starts, and goes back to the use
     * before when it ends. On a thread that is not counted, only the programs count.
     */
    public static void as(Use use, Runnable work) {
        var counted = COUNTED.get(Thread.currentThread());
        if (counted == null) {
            ScopedValue.where(CURRENT, use).run(work);
            return;
        }
        var before = counted.mark.use();
        switchTo(counted, use);
        try {
            ScopedValue.where(CURRENT, use).run(work);
        } finally {
            switchTo(counted, before);
        }
    }

    /**
     * The use the work on this thread is tagged with, or null when it is not tagged.
     */
    public static Use current() {
        return CURRENT.isBound() ? CURRENT.get() : null;
    }

    /**
     * Counts a program decaf4j started, with its children, for the work that started it, or for no work when it is not
     * tagged; its total is taken when it ends. {@code command} names it, as its command's file name.
     */
    public static void watch(Process process, String command) {
        var use = current();
        var pid = process.pid();
        watch(pid, command, (use == null) ? new Use("", null) : use);
        process.onExit().thenRun(() -> ended(pid));
    }

    /**
     * Counts a program decaf4j started without the JDK, such as a terminal's shell, for {@code use}; its owner calls
     * {@link #ended} once it has waited for it.
     */
    public static void watch(long pid, String command, Use use) {
        var name = Path.of(command).getFileName();
        RUNNING.put(pid, new Program(pid, (name == null) ? command : name.toString(), use));
    }

    /**
     * Takes the total of a program that has ended and been waited for: what decaf4j's ended children used since one last
     * ended, which is the program with its children unless two ended at once, and at least what was last read for it.
     */
    public static synchronized void ended(long pid) {
        var program = RUNNING.remove(pid);
        var now = endedChildren();
        var since = Math.max(0, now - reaped);
        reaped = now;
        if (program != null) {
            ENDED.merge(program.use, Math.max(since, program.seen), Long::sum);
        }
    }

    /**
     * Reads what decaf4j has used so far.
     */
    public static Reading read() {
        var at = System.nanoTime();
        var threads = new HashMap<Use, Long>();
        var countedIds = new HashSet<Long>();
        for (var entry : COUNTED.entrySet()) {
            var id = entry.getKey().threadId();
            countedIds.add(id);
            var before = entry.getValue().mark;
            var cpu = THREADS.getThreadCpuTime(id);
            // A thread that changed its use meanwhile has charged it, which is read below.
            if ((cpu >= 0) && (entry.getValue().mark == before)) {
                threads.merge(before.use(), Math.max(0, cpu - before.cpu()), Long::sum);
            }
        }
        for (var entry : CHARGED.entrySet()) {
            threads.merge(entry.getKey(), entry.getValue(), Long::sum);
        }
        var others = new HashMap<String, Long>();
        var ids = THREADS.getAllThreadIds();
        var infos = THREADS.getThreadInfo(ids);
        for (var i = 0; i < ids.length; i++) {
            if ((infos[i] == null) || countedIds.contains(ids[i])) {
                continue;
            }
            var cpu = THREADS.getThreadCpuTime(ids[i]);
            if (cpu > 0) {
                others.merge(infos[i].getThreadName(), cpu, Long::sum);
            }
        }
        var programs = new HashMap<>(ENDED);
        var running = new ArrayList<Running>();
        var linux = Files.isDirectory(PROC.resolve("self"));
        for (var program : RUNNING.values()) {
            var cpu = linux ? treeFromProc(program.pid) : treeFromHandles(program.pid);
            if (cpu < 0) {
                continue;
            }
            program.seen = Math.max(program.seen, cpu);
            programs.merge(program.use, program.seen, Long::sum);
            running.add(new Running(program.pid, program.command, program.use, program.seen));
        }
        var system = (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        return new Reading(at, Math.max(0, system.getProcessCpuTime()), threads, others, programs, running);
    }

    private static void runCounted(Use use, Runnable task) {
        var thread = Thread.currentThread();
        var counted = new Counted(new Mark(use, THREADS.getCurrentThreadCpuTime()));
        COUNTED.put(thread, counted);
        try {
            ScopedValue.where(CURRENT, use).run(task);
        } finally {
            switchTo(counted, use);
            COUNTED.remove(thread);
        }
    }

    /**
     * Charges what this thread used since its last mark to the mark's use, and marks it as counting for {@code use} from
     * now on.
     */
    private static void switchTo(Counted counted, Use use) {
        var now = THREADS.getCurrentThreadCpuTime();
        var mark = counted.mark;
        CHARGED.merge(mark.use(), Math.max(0, now - mark.cpu()), Long::sum);
        counted.mark = new Mark(use, now);
    }

    /**
     * The CPU time of a process and of every process under it, the ended ones its processes waited for included, as
     * {@code /proc} gives them; -1 when it has ended.
     */
    private static long treeFromProc(long pid) {
        var total = 0L;
        var seen = new HashSet<Long>();
        var pending = new ArrayList<Long>(List.of(pid));
        while (!pending.isEmpty()) {
            var each = pending.removeLast();
            if (!seen.add(each)) {
                continue;
            }
            var cpu = procCpu(each);
            if (cpu < 0) {
                if (each == pid) {
                    return -1;
                }
                continue;
            }
            total += cpu;
            pending.addAll(procChildren(each));
        }
        return total;
    }

    /**
     * A process's CPU time with that of its children it waited for, from {@code /proc/<pid>/stat}: user and system time,
     * of its own and of those children; -1 when it is gone.
     */
    private static long procCpu(long pid) {
        try {
            var stat = Files.readString(PROC.resolve(Long.toString(pid)).resolve("stat"));
            // The command, in parentheses, may hold spaces and parentheses itself; the fields follow its last one.
            var fields = stat.substring(stat.lastIndexOf(')') + 2).split(" ");
            var ticks = 0L;
            for (var i = 11; i <= 14; i++) {
                ticks += Long.parseLong(fields[i]);
            }
            return ticks * NANOS_PER_TICK;
        } catch (IOException | RuntimeException _) {
            return -1;
        }
    }

    /**
     * The processes a process started that still run, from each of its threads' {@code children} file.
     */
    private static Set<Long> procChildren(long pid) {
        var children = new HashSet<Long>();
        try (var tasks = Files.newDirectoryStream(PROC.resolve(Long.toString(pid)).resolve("task"))) {
            for (var task : tasks) {
                var text = Files.readString(task.resolve("children")).strip();
                if (!text.isEmpty()) {
                    for (var child : text.split(" ")) {
                        children.add(Long.parseLong(child));
                    }
                }
            }
        } catch (IOException | RuntimeException _) {
            // Gone meanwhile, or a kernel without the children files: what was found is counted.
        }
        return children;
    }

    /**
     * The CPU time of a process and of the processes under it that still run, as the JDK reports them; -1 when it has
     * ended.
     */
    private static long treeFromHandles(long pid) {
        var handle = ProcessHandle.of(pid);
        if (handle.isEmpty() || !handle.get().isAlive()) {
            return -1;
        }
        var total = cpuOf(handle.get());
        for (var child : handle.get().descendants().toList()) {
            total += cpuOf(child);
        }
        return total;
    }

    private static long cpuOf(ProcessHandle handle) {
        return handle.info().totalCpuDuration().map(Duration::toNanos).orElse(0L);
    }

    /**
     * The CPU time of decaf4j's children that ended and were waited for, from {@code /proc/self/stat}; 0 where there is
     * no {@code /proc}.
     */
    private static long endedChildren() {
        try {
            var stat = Files.readString(PROC.resolve("self").resolve("stat"));
            var fields = stat.substring(stat.lastIndexOf(')') + 2).split(" ");
            return (Long.parseLong(fields[13]) + Long.parseLong(fields[14])) * NANOS_PER_TICK;
        } catch (IOException | RuntimeException _) {
            return 0;
        }
    }
}
