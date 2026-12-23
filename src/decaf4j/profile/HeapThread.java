package decaf4j.profile;

import java.util.List;

/**
 * A thread in a heap dump: the object that stands for it, and its stack, innermost frame first.
 */
public value record HeapThread(int object, List<StackLine> stack) {

    public HeapThread {
        stack = List.copyOf(stack);
    }
}
