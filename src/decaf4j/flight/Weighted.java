package decaf4j.flight;

import decaf4j.profile.StackLine;
import java.util.List;

/**
 * Something recorded at a place in the program, which counts for so much: a look at a running thread, a wait, or memory
 * allocated.
 */
public interface Weighted {

    /**
     * The stack, the method that ran first.
     */
    List<StackLine> stack();

    long weight();
}
