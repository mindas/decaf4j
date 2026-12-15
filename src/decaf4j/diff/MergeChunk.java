package decaf4j.diff;

/**
 * One stretch of a three-way merge: lines {@code [baseStart, baseEnd)} of the common ancestor, and the lines that
 * stand in their place in each side.
 */
public value record MergeChunk(Kind kind, int baseStart, int baseEnd, int oursStart, int oursEnd, int theirsStart, int theirsEnd) {

    /**
     * Which sides changed this stretch.
     */
    public enum Kind {

        /**
         * Neither side changed it.
         */
        UNCHANGED,

        /**
         * Only our side changed it.
         */
        OURS,

        /**
         * Only their side changed it.
         */
        THEIRS,

        /**
         * Both sides made the same change.
         */
        BOTH,

        /**
         * The sides changed it differently.
         */
        CONFLICT
    }

    public boolean changes(Side side) {
        return switch (kind) {
            case UNCHANGED -> false;
            case OURS -> side == Side.OURS;
            case THEIRS -> side == Side.THEIRS;
            case BOTH, CONFLICT -> true;
        };
    }

    public int start(Side side) {
        return (side == Side.OURS) ? oursStart : theirsStart;
    }

    public int end(Side side) {
        return (side == Side.OURS) ? oursEnd : theirsEnd;
    }
}
