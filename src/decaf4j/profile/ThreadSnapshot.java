package decaf4j.profile;

import java.util.List;

/**
 * A thread as one dump shows it.
 *
 * @param key         what tells it from the other threads, in this dump and the next
 * @param cpuMillis   the CPU time it has used, or -1 when the dump doesn't say
 * @param stack       its frames, innermost first; empty for most of the JVM's own threads
 * @param waitingFor  the lock or condition it waits for, or null
 * @param entering    whether it waits to enter {@code waitingFor}, which another thread holds, rather than to be notified
 * @param held        the locks it holds: monitors, and {@code java.util.concurrent} locks when the dump lists them
 */
public value record ThreadSnapshot(Key key,
                                   boolean daemon,
                                   double cpuMillis,
                                   ThreadState state,
                                   List<StackLine> stack,
                                   Lock waitingFor,
                                   boolean entering,
                                   List<Lock> held) {

    /**
     * A thread's name and its number in the JVM (0 when the dump doesn't say).
     */
    public value record Key(String name, long number) {
    }

    /**
     * An object threads lock or wait on: its address in the dump, and its class.
     */
    public value record Lock(String address, String className) {

        @Override
        public String toString() {
            return className + " <" + address + ">";
        }
    }

    public ThreadSnapshot {
        held = List.copyOf(held);
    }

    public String name() {
        return key.name();
    }

    /**
     * Whether it is one of the JVM's own threads, such as its compilers, which run no Java code.
     */
    public boolean isJvmOwn() {
        return stack.isEmpty();
    }
}
