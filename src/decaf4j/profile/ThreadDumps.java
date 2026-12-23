package decaf4j.profile;

import com.google.common.collect.Interner;
import com.google.common.collect.Interners;
import decaf4j.profile.ThreadSnapshot.Key;
import decaf4j.profile.ThreadSnapshot.Lock;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Reads the text of thread dumps, as {@code jstack}, {@code jcmd Thread.print} and a JVM sent {@code SIGQUIT} write
 * them, wherever they are in the text: a program's log may have several, with its own output between them.
 */
public final class ThreadDumps {

    private static final String START = "Full thread dump";

    private static final Pattern TIME = Pattern.compile("\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}:\\d{2}.*");

    /**
     * A thread's first line: its name, which may have quotes in it, then its number and the rest.
     */
    private static final Pattern THREAD = Pattern.compile("^\"(.*)\"(?: #(\\d+))?(?= |$)(.*)$");

    private static final Pattern CPU = Pattern.compile(" cpu=([\\d.]+)ms");

    private static final Pattern STATE = Pattern.compile("^\\s+java\\.lang\\.Thread\\.State: (\\w+)");

    /**
     * A line about a lock: what the thread does with it, its address and its class.
     */
    private static final Pattern LOCK = Pattern.compile("^\\s*- ([a-zA-Z -]*(?:\\(\\) )?)\\s*<(0x[0-9a-f]+)>(?: \\(an? (.+)\\))?.*");

    /**
     * Stacks seen, so that a program sampled for an hour keeps an idle thread's stack once.
     */
    private static final Interner<List<StackLine>> STACKS = Interners.newWeakInterner();

    /**
     * What is read of a thread, line by line.
     *
     * <p>Identity class: it changes as its lines are read.
     */
    private static final class Reading {

        private final Key key;
        private final boolean daemon;
        private final double cpu;
        private final List<StackLine> stack = new ArrayList<>();
        private final List<Lock> held = new ArrayList<>();
        private String state;
        private Lock waitingFor;
        private boolean entering;

        private Reading(String name, String number, String rest) {
            key = new Key(name, (number == null) ? 0 : Long.parseLong(number));
            daemon = rest.contains(" daemon ");
            var matcher = CPU.matcher(rest);
            cpu = matcher.find() ? Double.parseDouble(matcher.group(1)) : -1;
        }

        private ThreadSnapshot finish() {
            var frames = STACKS.intern(List.copyOf(stack));
            return new ThreadSnapshot(key, daemon, cpu, ThreadState.of(state, frames), frames, waitingFor, entering, held);
        }

        private void read(String line) {
            var trimmed = line.strip();
            if (trimmed.startsWith("at ")) {
                var frame = StackLine.parse(trimmed.substring(3));
                if (frame != null) {
                    stack.add(frame);
                }
                return;
            }
            if (state == null) {
                var matcher = STATE.matcher(line);
                if (matcher.find()) {
                    state = matcher.group(1);
                }
                return;
            }
            var matcher = LOCK.matcher(line);
            if (matcher.matches()) {
                lock(matcher.group(1).strip(), new Lock(matcher.group(2), (matcher.group(3) == null) ? "an object" : matcher.group(3)));
            }
        }

        private void lock(String what, Lock lock) {
            switch (what) {
                case "locked", "" -> held.add(lock);
                case "waiting on", "parking to wait for" -> waitingFor = (waitingFor == null) ? lock : waitingFor;
                case "waiting to lock", "waiting to re-lock in wait()" -> {
                    waitingFor = lock;
                    entering = true;
                }
                default -> {
                }
            }
        }
    }

    private ThreadDumps() {
    }

    /**
     * The dumps in {@code text}, in order; none when it has no thread in it.
     */
    public static List<ThreadDump> parse(String text) {
        var dumps = new ArrayList<ThreadDump>();
        var threads = new ArrayList<ThreadSnapshot>();
        Reading thread = null;
        var time = "";
        var nextTime = "";
        for (var line : (Iterable<String>) text.lines()::iterator) {
            if (line.startsWith(START)) {
                add(threads, thread);
                addDump(dumps, time, threads);
                thread = null;
                time = nextTime;
                nextTime = "";
                continue;
            }
            if (TIME.matcher(line).matches()) {
                nextTime = line.strip();
                continue;
            }
            if (line.startsWith("Found one Java-level deadlock") || line.startsWith("Found one deadlock")) {
                // What follows repeats the stacks of threads already read.
                add(threads, thread);
                thread = null;
                addDump(dumps, time, threads);
                time = "";
                continue;
            }
            var matcher = THREAD.matcher(line);
            if (matcher.matches() && isHeader(matcher.group(3))) {
                add(threads, thread);
                thread = new Reading(matcher.group(1), matcher.group(2), matcher.group(3) + " ");
            } else if (thread != null) {
                thread.read(line);
            }
        }
        add(threads, thread);
        addDump(dumps, time, threads);
        return List.copyOf(dumps);
    }

    private static boolean isHeader(String rest) {
        return rest.contains("prio=") || rest.contains("tid=") || rest.contains("nid=");
    }

    /**
     * Adds a thread read whole; the JVM's garbage collection threads, which have no state, are left out.
     */
    private static void add(List<ThreadSnapshot> threads, Reading thread) {
        if ((thread != null) && (thread.state != null)) {
            threads.add(thread.finish());
        }
    }

    private static void addDump(List<ThreadDump> dumps, String time, List<ThreadSnapshot> threads) {
        if (!threads.isEmpty()) {
            dumps.add(new ThreadDump(time, threads));
            threads.clear();
        }
    }
}
