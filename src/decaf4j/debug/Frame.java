package decaf4j.debug;

/**
 * A frame of a suspended thread's stack, newest first ({@code index} 0 is where the thread stopped). {@code sourcePath}
 * is the source file below the folder its packages start in ({@code app/Main.java}), or null when the class was
 * compiled without it; {@code line} is -1 when not known, as in native methods.
 */
public value record Frame(int index, String className, String methodName, String sourcePath, int line) {

    /**
     * The frame as a stack trace shows it: {@code app.Main.run(Main.java:12)}.
     */
    public String label() {
        String where;
        if (sourcePath == null) {
            where = "Unknown Source";
        } else if (line < 0) {
            where = sourceName();
        } else {
            where = sourceName() + ":" + line;
        }
        return className + "." + methodName + "(" + where + ")";
    }

    /**
     * The source file's name, or null when not known.
     */
    public String sourceName() {
        return (sourcePath == null) ? null : sourcePath.substring(sourcePath.lastIndexOf('/') + 1);
    }

    /**
     * The class the source file is named after: the frame's class without its nested class names.
     */
    public String topLevelClassName() {
        var dollar = className.indexOf('$');
        return (dollar < 0) ? className : className.substring(0, dollar);
    }
}
