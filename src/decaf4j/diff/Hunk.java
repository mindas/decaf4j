package decaf4j.diff;

/**
 * A place where two sequences differ: items {@code [fromStart, fromEnd)} of the first were replaced by items
 * {@code [toStart, toEnd)} of the second. One side is empty for a pure insertion or deletion.
 */
public value record Hunk(int fromStart, int fromEnd, int toStart, int toEnd) {

    public int fromLength() {
        return fromEnd - fromStart;
    }

    public int toLength() {
        return toEnd - toStart;
    }
}
