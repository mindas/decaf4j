package decaf4j.profile;

import decaf4j.profile.ThreadSnapshot.Key;
import decaf4j.profile.ThreadSnapshot.Lock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The threads of a JVM at one moment, with who holds the locks others wait for.
 *
 * <p>Identity class: it is one moment of a program, kept once however many views show it.
 */
public final class ThreadDump {

    /**
     * Threads whose stacks are the same, frame by frame, as an idle pool's are.
     */
    public value record Group(List<StackLine> stack, List<ThreadSnapshot> threads) {
    }

    private final String time;
    private final List<ThreadSnapshot> threads;
    private final Map<Key, ThreadSnapshot> byKey = new HashMap<>();
    private final Map<String, ThreadSnapshot> holders = new HashMap<>();

    /**
     * @param time when it was taken, as the dump says it; empty when it doesn't
     */
    ThreadDump(String time, List<ThreadSnapshot> threads) {
        this.time = time;
        this.threads = List.copyOf(threads);
        for (var thread : threads) {
            byKey.put(thread.key(), thread);
            for (var lock : thread.held()) {
                // A thread in Object.wait() is listed as having locked the monitor it gave up.
                if (!lock.equals(thread.waitingFor())) {
                    holders.put(lock.address(), thread);
                }
            }
        }
    }

    public String time() {
        return time;
    }

    public List<ThreadSnapshot> threads() {
        return threads;
    }

    /**
     * The thread as it is in this dump, or null when it isn't there.
     */
    public ThreadSnapshot thread(Key key) {
        return byKey.get(key);
    }

    /**
     * The thread that holds the lock, or null when the dump doesn't show one.
     */
    public ThreadSnapshot holder(Lock lock) {
        return (lock == null) ? null : holders.get(lock.address());
    }

    /**
     * The threads that wait for a lock {@code thread} holds, themselves holding others up or not.
     */
    public List<ThreadSnapshot> heldUpBy(ThreadSnapshot thread) {
        return threads.stream()
            .filter(each -> !each.key().equals(thread.key()))
            .filter(each -> isHolder(thread, each.waitingFor()))
            .toList();
    }

    private boolean isHolder(ThreadSnapshot thread, Lock lock) {
        var holder = holder(lock);
        return (holder != null) && holder.key().equals(thread.key());
    }

    /**
     * The threads that hold others up and wait for no one: where a jam starts.
     */
    public List<ThreadSnapshot> jamming() {
        return threads.stream()
            .filter(each -> holder(each.waitingFor()) == null)
            .filter(each -> !heldUpBy(each).isEmpty())
            .toList();
    }

    /**
     * The deadlocks: each a ring of threads, every one waiting for a lock the next holds, the last for the first's.
     */
    public List<List<ThreadSnapshot>> deadlocks() {
        var rings = new ArrayList<List<ThreadSnapshot>>();
        Set<Key> seen = new LinkedHashSet<>();
        for (var thread : threads) {
            var path = new LinkedHashMap<Key, ThreadSnapshot>();
            var next = thread;
            while ((next != null) && seen.add(next.key())) {
                path.put(next.key(), next);
                next = holder(next.waitingFor());
            }
            if ((next != null) && path.containsKey(next.key())) {
                var chain = List.copyOf(path.values());
                var start = List.copyOf(path.keySet()).indexOf(next.key());
                if (chain.size() - start > 1) {
                    rings.add(chain.subList(start, chain.size()));
                }
            }
        }
        return rings;
    }

    /**
     * The threads that run Java code, those with the same stack together, the largest groups first.
     */
    public List<Group> groups() {
        var byStack = new LinkedHashMap<List<StackLine>, List<ThreadSnapshot>>();
        for (var thread : threads) {
            if (!thread.isJvmOwn()) {
                byStack.computeIfAbsent(thread.stack(), _ -> new ArrayList<>()).add(thread);
            }
        }
        return byStack.entrySet().stream()
            .map(entry -> new Group(entry.getKey(), List.copyOf(entry.getValue())))
            .sorted(Comparator.comparingInt((Group group) -> group.threads().size()).reversed())
            .toList();
    }
}
