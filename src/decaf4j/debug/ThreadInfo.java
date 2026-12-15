package decaf4j.debug;

import java.util.Locale;

/**
 * A thread of the program being debugged: its name, what it is doing ({@code RUNNING}, {@code WAIT}, …), and whether
 * the debugger holds it suspended, so its stack can be shown.
 */
public value record ThreadInfo(long id, String name, String state, boolean suspended) {

    /**
     * The thread's name, with what it is doing unless it is simply running (or stopped where it ran).
     */
    public String label() {
        return state.equals("RUNNING") ? name : name + " (" + state.toLowerCase(Locale.ROOT) + ")";
    }
}
