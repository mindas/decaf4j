package decaf4j.debug;

import java.util.List;

/**
 * The program stopped: at a breakpoint, after a step, or because the user paused it. {@code threadId} is the thread that
 * stopped (with the user's pause, the one picked to show), {@code frames} its stack, newest first, and {@code threads}
 * all the program's threads.
 */
public value record Pause(long threadId, String reason, List<Frame> frames, List<ThreadInfo> threads) {

    public Pause {
        frames = List.copyOf(frames);
        threads = List.copyOf(threads);
    }
}
