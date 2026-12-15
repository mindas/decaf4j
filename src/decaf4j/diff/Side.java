package decaf4j.diff;

/**
 * One of the two versions being merged into their common ancestor.
 */
public enum Side {
    OURS,
    THEIRS;

    public Side other() {
        return (this == OURS) ? THEIRS : OURS;
    }
}
