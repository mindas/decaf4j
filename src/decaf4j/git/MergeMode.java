package decaf4j.git;

/**
 * How {@code git merge} joins a branch into the current one.
 */
public enum MergeMode {
    DEFAULT("Merge (fast-forward if possible)"),
    NO_FF("Merge commit (--no-ff)"),
    FF_ONLY("Fast-forward only (--ff-only)"),
    SQUASH("Squash into one change to commit (--squash)");

    private final String description;

    MergeMode(String description) {
        this.description = description;
    }

    @Override
    public String toString() {
        return description;
    }
}
