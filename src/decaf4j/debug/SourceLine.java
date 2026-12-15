package decaf4j.debug;

/**
 * A breakpoint as the program sees it: a line (counted from 1) of the source file {@code fileName} in a package (empty
 * for the unnamed one), and the condition it stops on (empty to stop always). A class's debugging information names
 * its source file only so, not by its path on disk.
 */
public value record SourceLine(String packageName, String fileName, int line, String condition) {

    public SourceLine {
        condition = (condition == null) ? "" : condition.strip();
    }

    /**
     * A line to stop at always, as Run to Cursor does.
     */
    public SourceLine(String packageName, String fileName, int line) {
        this(packageName, fileName, line, "");
    }

    /**
     * The file's path below the folder its packages start in, as a class's debugging information gives it:
     * {@code app/model/Order.java}.
     */
    public String sourcePath() {
        return packageName.isEmpty() ? fileName : packageName.replace('.', '/') + "/" + fileName;
    }

    @Override
    public String toString() {
        return fileName + ":" + line;
    }
}
