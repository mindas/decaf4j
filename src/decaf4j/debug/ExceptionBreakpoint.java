package decaf4j.debug;

import java.util.List;
import java.util.regex.Pattern;

/**
 * An exception breakpoint: the debugger stops a program where it throws an exception of class {@code className} (as
 * the JVM names it, {@code app.Outer$Failure} for a nested class) or of a subclass, when the exception is
 * {@code caught} by the program, {@code uncaught}, or either. {@code java.lang.Throwable} stands for every exception.
 * With a {@code condition}, it stops only when that is true in the frame that threw.
 */
public value record ExceptionBreakpoint(String className, boolean caught, boolean uncaught, String condition) {

    /**
     * Classes so general that the program and the JDK catch their exceptions all the time: a new breakpoint on one stops
     * only where they are not caught.
     */
    private static final List<String> GENERAL = List.of(
        "java.lang.Throwable",
        "java.lang.Exception",
        "java.lang.RuntimeException",
        "java.lang.Error"
    );

    private static final Pattern NAME = Pattern.compile("\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*(\\.\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*)*");

    public ExceptionBreakpoint {
        className = className.strip();
        condition = (condition == null) ? "" : condition.strip();
        if (!isClassName(className)) {
            throw new IllegalArgumentException("Not a class name: " + className);
        }
    }

    /**
     * A new breakpoint on a class, as one is first added: stopping where its exceptions are caught too, unless the class
     * is one of the most general ones.
     */
    public static ExceptionBreakpoint of(String className) {
        return new ExceptionBreakpoint(className, !GENERAL.contains(className.strip()), true, "");
    }

    /**
     * Whether a text is a class's name as the JVM gives it: identifiers joined by dots, with {@code $} in nested ones.
     */
    public static boolean isClassName(String text) {
        return NAME.matcher(text).matches();
    }

    public boolean isConditional() {
        return !condition.isEmpty();
    }

    /**
     * When it stops, as {@code caught and uncaught}.
     */
    public String when() {
        if (caught && uncaught) {
            return "caught and uncaught";
        }
        if (caught) {
            return "caught";
        }
        return uncaught ? "uncaught" : "never";
    }
}
