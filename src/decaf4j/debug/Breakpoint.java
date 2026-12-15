package decaf4j.debug;

import java.nio.file.Path;

/**
 * A line breakpoint: the debugger stops a program before it runs the code of {@code line} (counted from 1, as editors
 * number lines) in {@code file}. With a {@code condition}, a Java expression, it stops only when that is true there;
 * an empty condition always stops.
 */
public value record Breakpoint(Path file, int line, String condition) {

    public Breakpoint {
        file = file.toAbsolutePath().normalize();
        condition = (condition == null) ? "" : condition.strip();
        if (line < 1) {
            throw new IllegalArgumentException("Lines are counted from 1: " + line);
        }
    }

    /**
     * A breakpoint that always stops.
     */
    public Breakpoint(Path file, int line) {
        this(file, line, "");
    }

    public boolean isConditional() {
        return !condition.isEmpty();
    }

    /**
     * Whether this is the breakpoint of a file's line, whatever its condition.
     */
    public boolean isAt(Path otherFile, int otherLine) {
        return (line == otherLine) && file.equals(otherFile.toAbsolutePath().normalize());
    }
}
