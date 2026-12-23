package decaf4j.profile;

import decaf4j.profile.ThreadSnapshot.Key;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Dumps of one program, taken one after another: what each of its threads did over time, and the CPU it used.
 *
 * <p>Identity class: it grows as the program is watched. It is not thread-safe; the window that shows it owns it.
 */
public final class ThreadTimeline {

    /**
     * The most samples kept: half an hour, at one a second. The oldest are dropped.
     */
    public static final int LIMIT = 1800;

    private value record Sample(ThreadDump dump, long nanoTime) {
    }

    /**
     * A thread seen, and the numbers of the first and last samples it was in, counted from the start.
     */
    private value record Seen(int first, int last, boolean jvmOwn) {
    }

    private final List<Sample> samples = new ArrayList<>();
    private final Map<Key, Seen> seen = new HashMap<>();
    private final List<Key> order = new ArrayList<>();
    private int dropped;

    /**
     * Adds what the program's threads did at {@code nanoTime}.
     */
    public void add(ThreadDump dump, long nanoTime) {
        samples.add(new Sample(dump, nanoTime));
        var number = dropped + samples.size() - 1;
        for (var thread : dump.threads()) {
            var before = seen.get(thread.key());
            if (before == null) {
                order.add(thread.key());
                seen.put(thread.key(), new Seen(number, number, thread.isJvmOwn()));
            } else {
                seen.put(thread.key(), new Seen(before.first(), number, before.jvmOwn() && thread.isJvmOwn()));
            }
        }
        if (samples.size() > LIMIT) {
            samples.removeFirst();
            dropped++;
            order.removeIf(key -> seen.get(key).last() < dropped);
            seen.keySet().retainAll(List.copyOf(order));
        }
    }

    public int size() {
        return samples.size();
    }

    public boolean isEmpty() {
        return samples.isEmpty();
    }

    /**
     * How many samples were dropped to stay within {@link #LIMIT}: a sample's place counts from after them.
     */
    public int dropped() {
        return dropped;
    }

    public ThreadDump dump(int sample) {
        return samples.get(sample).dump();
    }

    /**
     * Seconds from the first sample kept to this one.
     */
    public double seconds(int sample) {
        return (samples.get(sample).nanoTime() - samples.getFirst().nanoTime()) / 1e9;
    }

    /**
     * The threads seen, in the order they appeared; without {@code jvmOwn}, only those that run Java code.
     */
    public List<Key> threads(boolean jvmOwn) {
        return order.stream()
            .filter(key -> jvmOwn || !seen.get(key).jvmOwn())
            .toList();
    }

    /**
     * What the thread was doing in a sample, or null when it wasn't there.
     */
    public ThreadState state(Key key, int sample) {
        var thread = dump(sample).thread(key);
        return (thread == null) ? null : thread.state();
    }

    /**
     * The share of one processor the thread used from {@code from} to {@code to}, in percent; -1 when it can't be told.
     */
    public double cpu(Key key, int from, int to) {
        var first = Math.max(0, from);
        if (to <= first) {
            return -1;
        }
        var before = dump(first).thread(key);
        var after = dump(to).thread(key);
        if ((before == null) || (after == null) || (before.cpuMillis() < 0) || (after.cpuMillis() < 0)) {
            return -1;
        }
        var millis = (samples.get(to).nanoTime() - samples.get(first).nanoTime()) / 1e6;
        return (millis <= 0) ? -1 : Math.max(0, 100 * (after.cpuMillis() - before.cpuMillis()) / millis);
    }
}
