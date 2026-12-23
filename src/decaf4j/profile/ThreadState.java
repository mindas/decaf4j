package decaf4j.profile;

import java.util.List;
import java.util.Set;

/**
 * What a thread is doing. The JVM calls a thread that waits in a system call runnable; those known to wait for input
 * or output there are told apart as {@link #IO}, by the native method on top of their stack.
 */
public enum ThreadState {

    RUNNING("Running"),
    IO("In I/O"),
    BLOCKED("Blocked"),
    WAITING("Waiting"),
    TIMED_WAITING("Timed waiting");

    /**
     * Native methods of the JDK's that wait in the system for input, output or an event.
     */
    private static final Set<String> IO_METHODS = Set.of(
        "accept", "accept0", "connect0", "epollWait", "wait", "wait0", "poll", "poll0", "kevent", "keventPoll", "read0", "readv0",
        "readBytes", "readBytes0", "socketRead0", "receive0", "recv0", "socketAccept", "write0", "writeBytes", "waitForProcessExit0",
        "GetQueuedCompletionStatus", "read"
    );

    private final String label;

    ThreadState(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /**
     * The state a dump's {@code java.lang.Thread.State} and the thread's stack say it is in.
     */
    static ThreadState of(String javaState, List<StackLine> stack) {
        return switch (javaState) {
            case "BLOCKED" -> BLOCKED;
            case "TIMED_WAITING" -> TIMED_WAITING;
            case "RUNNABLE" -> runnable(stack);
            default -> WAITING;
        };
    }

    private static ThreadState runnable(List<StackLine> stack) {
        if (stack.isEmpty() || !stack.getFirst().nativeMethod()) {
            return RUNNING;
        }
        var method = stack.getFirst().method();
        if (method.equals("waitForReferencePendingList")) {
            // The JDK's Reference Handler, which waits for the garbage collector.
            return WAITING;
        }
        return IO_METHODS.contains(method) ? IO : RUNNING;
    }
}
