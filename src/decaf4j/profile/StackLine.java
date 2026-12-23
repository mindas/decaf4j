package decaf4j.profile;

/**
 * One frame of a thread's stack: the class as the JVM names it, the method, the source file's name (null when the dump
 * doesn't say) and the line (0 when there is none, as in native methods).
 */
public value record StackLine(String className, String method, String file, int line, boolean nativeMethod) {

    /**
     * Reads what follows {@code at } in a dump or a stack trace: {@code java.lang.Thread.sleep(java.base@28/Thread.java:618)}
     * or {@code java.base/java.lang.Thread.sleep(Thread.java:618)}; null when it is not a frame.
     */
    static StackLine parse(String text) {
        var open = text.indexOf('(');
        var close = text.lastIndexOf(')');
        if ((open < 0) || (close < open)) {
            return null;
        }
        var name = text.substring(0, open);
        var slash = name.lastIndexOf('/');
        // A hidden class has a slash in its own name: LambdaForm$MH/0x000000008a235800.
        if ((slash >= 0) && !name.startsWith("0x", slash + 1)) {
            name = name.substring(slash + 1);
        }
        var dot = name.lastIndexOf('.');
        if (dot <= 0) {
            return null;
        }
        var source = text.substring(open + 1, close);
        source = source.substring(source.lastIndexOf('/') + 1);
        var className = name.substring(0, dot);
        var method = name.substring(dot + 1);
        if (source.equals("Native Method")) {
            return new StackLine(className, method, null, 0, true);
        }
        var colon = source.lastIndexOf(':');
        if (colon < 0) {
            return new StackLine(className, method, source.endsWith(".java") ? source : null, 0, false);
        }
        try {
            return new StackLine(className, method, source.substring(0, colon), Integer.parseInt(source.substring(colon + 1)), false);
        } catch (NumberFormatException _) {
            return new StackLine(className, method, null, 0, false);
        }
    }

    /**
     * The frame as a stack trace shows it, without the module.
     */
    @Override
    public String toString() {
        return className + "." + method + "(" + source() + ")";
    }

    private String source() {
        if (nativeMethod) {
            return "Native Method";
        }
        if (file == null) {
            return "Unknown Source";
        }
        return (line > 0) ? file + ":" + line : file;
    }
}
