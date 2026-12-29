package decaf4j.flight;

import decaf4j.profile.StackLine;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tells a thread that waits for work from one that is held up in it.
 */
final class Idle {

    /**
     * Methods in which a pool's thread waits for its next task, by the end of their class's name, as Akka and Netty have
     * copies of the JDK's pools.
     */
    private static final Map<String, Set<String>> WAITING_FOR_WORK = Map.of(
        "ThreadPoolExecutor", Set.of("getTask"),
        "ForkJoinPool", Set.of("awaitWork", "idleAwaitWork", "scan"),
        "TimerThread", Set.of("mainLoop"),
        "ReferenceQueue", Set.of("remove", "remove0", "await"),
        "SingleThreadEventExecutor", Set.of("takeTask"),
        "HashedWheelTimer$Worker", Set.of("waitForNextTick"),
        "Unsafe$WorkerThread", Set.of("park")
    );

    private Idle() {
    }

    static boolean is(WaitKind kind, List<StackLine> stack) {
        return switch (kind) {
            case PARK, MONITOR, SLEEP -> stack.stream().anyMatch(Idle::waitsForWork);
            case LOCK, SOCKET, FILE -> false;
        };
    }

    private static boolean waitsForWork(StackLine line) {
        var name = line.className().substring(line.className().lastIndexOf('.') + 1);
        return WAITING_FOR_WORK.getOrDefault(name, Set.of()).contains(line.method());
    }
}
