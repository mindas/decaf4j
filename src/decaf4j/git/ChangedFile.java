package decaf4j.git;

/**
 * A file that differs between two commits: git's status letter (A, M, D, R, C, T), its path, and for a rename or copy
 * the path it came from.
 */
public value record ChangedFile(char status, String path, String oldPath) {

    /**
     * The path the file had on the old side.
     */
    public String pathBefore() {
        return (oldPath == null) ? path : oldPath;
    }
}
