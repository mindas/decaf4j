package decaf4j.history;

/**
 * Something local history remembers: a change of a file, or a label put on the time it came.
 */
public sealed interface Entry {

    /**
     * What happened to a file.
     */
    enum Kind {

        /**
         * Nothing: it is what the file held when its history starts.
         */
        BASE,
        CREATED,
        CHANGED,
        DELETED
    }

    /**
     * When it happened, in milliseconds since 1970.
     */
    long time();

    /**
     * A file, by its path from the project folder with forward slashes, was changed. Changes noticed together have the
     * same {@code batch}. {@code cause} says what changed it, or is null; {@code from} is the path the file had before,
     * when it was moved. {@code digest} names what it holds since, null when that is not kept, as a binary or very large
     * file's, or when it is deleted; {@code size} and {@code modified} are the file's then, to tell when it changed again.
     */
    value record Change(long time,
                        long batch,
                        String path,
                        Kind kind,
                        String cause,
                        String from,
                        String digest,
                        long size,
                        long modified) implements Entry {

        /**
         * The same content as where the file's history starts, in one batch with every other file's.
         */
        Change asBase() {
            return new Change(time, 0, path, Kind.BASE, null, null, digest, size, modified);
        }
    }

    /**
     * A name for how the project was at a moment, put by the user or for something that happened, such as a commit.
     */
    value record Label(long time, String text) implements Entry {
    }
}
